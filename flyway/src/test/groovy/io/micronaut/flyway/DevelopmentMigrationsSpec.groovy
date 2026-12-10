package io.micronaut.flyway

import groovy.sql.Sql
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.Location
import org.flywaydb.core.api.callback.Callback
import org.flywaydb.core.api.callback.Context
import org.flywaydb.core.api.callback.Event
import org.flywaydb.core.api.configuration.Configuration
import org.flywaydb.core.api.configuration.FluentConfiguration
import org.flywaydb.core.api.locations.LocationParser
import org.flywaydb.core.api.resource.LoadableResource
import org.flywaydb.core.api.migration.baseline.BaselineMigrationConfigurationExtension
import org.codehaus.groovy.control.CompilationUnit
import org.flywaydb.core.internal.scanner.ReadOnlyLocationHandler
import org.codehaus.groovy.control.CompilerConfiguration
import spock.lang.IgnoreIf
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * What development mode asks Flyway before it restarts the application for a migration that changed.
 */
class DevelopmentMigrationsSpec extends Specification {

    static final List<String> RECORDED = Collections.synchronizedList([])

    @TempDir
    Path directory

    String url = "jdbc:h2:mem:probe-${UUID.randomUUID()};DB_CLOSE_DELAY=-1"

    void 'a start applies a new migration, and nothing once it is applied'() {
        given:
        migration('V1__owners.sql', 'CREATE TABLE OWNERS (ID INT PRIMARY KEY);')
        Flyway flyway = configure().load()
        flyway.migrate()

        expect:
        outcome(flyway).kind() == DevelopmentMigrations.Kind.NOTHING

        when:
        migration('V2__nick.sql', 'ALTER TABLE OWNERS ADD COLUMN NICK VARCHAR(30);')

        then:
        outcome(flyway) == DevelopmentMigrations.StartOutcome.APPLY
    }

    void 'a new migration on the class path is found though the application scanned it before'() {
        given:
        Path root = Files.createDirectories(directory.resolve('classes'))
        Path location = Files.createDirectories(root.resolve('db/probe'))
        Files.writeString(location.resolve('V1__owners.sql'), 'CREATE TABLE OWNERS (ID INT PRIMARY KEY);')
        URLClassLoader loader = new URLClassLoader([root.toUri().toURL()] as URL[], getClass().classLoader)
        Flyway flyway = Flyway.configure(loader).dataSource(url, 'sa', '').locations('classpath:db/probe').load()
        flyway.migrate()

        when:
        Files.writeString(location.resolve('V2__nick.sql'), 'ALTER TABLE OWNERS ADD COLUMN NICK VARCHAR(30);')

        then:
        outcome(flyway) == DevelopmentMigrations.StartOutcome.APPLY

        cleanup:
        loader?.close()
    }

    void 'an applied migration edited is refused, unless a start cleans the schema first'() {
        given:
        migration('V1__owners.sql', 'CREATE TABLE OWNERS (ID INT PRIMARY KEY);')
        Flyway flyway = configure().load()
        flyway.migrate()
        migration('V1__owners.sql', 'CREATE TABLE OWNERS (ID INT PRIMARY KEY, EDITED INT);')

        when:
        DevelopmentMigrations.StartOutcome refused = outcome(flyway)

        then:
        refused.kind() == DevelopmentMigrations.Kind.REFUSE
        refused.refusal().contains('checksum mismatch')

        and:
        new DevelopmentMigrations(flyway.configuration, true, false).whatAStartWouldDo() == DevelopmentMigrations.StartOutcome.APPLY
    }

    void 'an applied migration edited is no refusal when a start does not validate'() {
        given:
        migration('V1__owners.sql', 'CREATE TABLE OWNERS (ID INT PRIMARY KEY);')
        Flyway flyway = configure().validateOnMigrate(false).load()
        flyway.migrate()
        migration('V1__owners.sql', 'CREATE TABLE OWNERS (ID INT PRIMARY KEY, EDITED INT);')

        expect:
        outcome(flyway) == DevelopmentMigrations.StartOutcome.NOTHING
    }

    void 'migrations that clash are refused rather than restarted for, whether or not a start cleans the schema'() {
        given:
        migration('V1__owners.sql', 'CREATE TABLE OWNERS (ID INT PRIMARY KEY);')
        Flyway flyway = configure().load()
        flyway.migrate()
        migration('V2__nick.sql', 'ALTER TABLE OWNERS ADD COLUMN NICK VARCHAR(30);')
        migration('V2__note.sql', 'ALTER TABLE OWNERS ADD COLUMN NOTE VARCHAR(30);')

        when:
        DevelopmentMigrations.StartOutcome refused = new DevelopmentMigrations(flyway.configuration, cleanSchema, false).whatAStartWouldDo()

        then:
        refused.kind() == DevelopmentMigrations.Kind.REFUSE
        refused.refusal().contains('more than one migration with version 2')

        where:
        cleanSchema << [false, true]
    }

    void 'asking runs none of the Java or SQL callbacks a start would run'() {
        given:
        List<Event> events = []
        Callback recording = new Callback() {
            boolean supports(Event event, Context context) { true }
            boolean canHandleInTransaction(Event event, Context context) { true }
            void handle(Event event, Context context) { events << event }
            String getCallbackName() { 'recording' }
        }
        migration('V1__owners.sql', 'CREATE TABLE OWNERS (ID INT PRIMARY KEY);')
        Flyway flyway = configure().callbacks(recording).load()
        flyway.migrate()
        events.clear()
        ['beforeValidate', 'afterValidate', 'beforeInfo', 'afterInfo'].each {
            migration("${it}.sql", "CREATE TABLE ${it.toUpperCase()} (ID INT);")
        }

        when:
        DevelopmentMigrations.StartOutcome nothing = outcome(flyway)
        migration('V2__nick.sql', 'ALTER TABLE OWNERS ADD COLUMN NICK VARCHAR(30);')
        DevelopmentMigrations.StartOutcome apply = outcome(flyway)

        then:
        nothing == DevelopmentMigrations.StartOutcome.NOTHING
        apply == DevelopmentMigrations.StartOutcome.APPLY
        events.isEmpty()
        tables().intersect(['BEFOREVALIDATE', 'AFTERVALIDATE', 'BEFOREINFO', 'AFTERINFO']).isEmpty()
    }

    void 'asking keeps the settings a customizer gave an extension'() {
        given:
        FluentConfiguration configuration = configure()
        configuration.pluginRegister.getPlugin(BaselineMigrationConfigurationExtension).baselineMigrationPrefix = 'BX'
        Flyway flyway = configuration.load()

        when: 'a baseline migration with the customized prefix is the only migration of an empty schema'
        migration('BX1__owners.sql', 'CREATE TABLE OWNERS (ID INT PRIMARY KEY);')

        then:
        flyway.info().pending().length == 1
        outcome(flyway) == DevelopmentMigrations.StartOutcome.APPLY
    }

    void 'asking runs no Java callback named by its class, nor one Flyway finds in db/callback'() {
        given: 'a callback in db/callback on the class path of the migrations'
        Path root = Files.createDirectories(directory.resolve('classes'))
        Files.writeString(Files.createDirectories(root.resolve('db/probe')).resolve('V1__owners.sql'), 'CREATE TABLE OWNERS (ID INT PRIMARY KEY);')
        CompilationUnit unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: root.toFile()), null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource('RecordingDbCallback.groovy', """
            package db.callback
            import org.flywaydb.core.api.callback.*
            class RecordingDbCallback implements Callback {
                boolean supports(Event event, Context context) { true }
                boolean canHandleInTransaction(Event event, Context context) { true }
                void handle(Event event, Context context) { ${DevelopmentMigrationsSpec.name}.RECORDED << ('db/callback ' + event) }
                String getCallbackName() { 'db/callback' }
            }
        """)
        unit.compile()
        URLClassLoader loader = new URLClassLoader([root.toUri().toURL()] as URL[], getClass().classLoader)

        and: 'one named by its class'
        Flyway flyway = Flyway.configure(loader).dataSource(url, 'sa', '').locations('classpath:db/probe')
            .callbacks(NamedCallback.name)
            .load()
        flyway.migrate()

        expect: 'a start runs both'
        RECORDED.any { it.startsWith('db/callback ') }
        RECORDED.any { it.startsWith('named ') }

        when:
        RECORDED.clear()
        DevelopmentMigrations.StartOutcome nothing = outcome(flyway)
        Files.writeString(root.resolve('db/probe/V2__nick.sql'), 'ALTER TABLE OWNERS ADD COLUMN NICK VARCHAR(30);')
        DevelopmentMigrations.StartOutcome apply = outcome(flyway)

        then: 'asking runs neither'
        nothing == DevelopmentMigrations.StartOutcome.NOTHING
        apply == DevelopmentMigrations.StartOutcome.APPLY
        RECORDED.isEmpty()

        cleanup:
        RECORDED.clear()
        loader?.close()
    }

    @IgnoreIf({ os.windows })
    void 'asking runs no script callback, among the migrations or in a callback location: #folder, separator #separator'() {
        given:
        Path migrations = Files.createDirectories(directory.resolve('migrations'))
        Path scripts = Files.createDirectories(directory.resolve(folder))
        Path ran = directory.resolve('ran')
        Files.writeString(migrations.resolve("V1${separator}owners.sql"), 'CREATE TABLE OWNERS (ID INT PRIMARY KEY);')
        FluentConfiguration configuration = Flyway.configure().dataSource(url, 'sa', '').locations("filesystem:${migrations}")
            .sqlMigrationSeparator(separator)
        if (scripts != migrations) {
            configuration.callbackLocations("filesystem:${scripts}")
        }
        Flyway flyway = configuration.load()
        flyway.migrate()
        // a separator may occur in the name of an event too, as 'a' does
        ['beforeValidate', "afterValidate${separator}note", 'beforeInfo', "afterInfo${separator}note"].each {
            Files.writeString(scripts.resolve("${it}.sh"), "echo '${it}' >> '${ran}'\n")
        }

        expect: 'a start runs them'
        flyway.validateWithResult().validationSuccessful
        Files.readAllLines(ran) == ['beforeValidate', "afterValidate${separator}note".toString()]

        when:
        Files.delete(ran)
        DevelopmentMigrations.StartOutcome nothing = outcome(flyway)
        Files.writeString(migrations.resolve("V2${separator}nick.sql"), 'ALTER TABLE OWNERS ADD COLUMN NICK VARCHAR(30);')
        DevelopmentMigrations.StartOutcome apply = outcome(flyway)

        then: 'asking runs none'
        nothing == DevelopmentMigrations.StartOutcome.NOTHING
        apply == DevelopmentMigrations.StartOutcome.APPLY
        !Files.exists(ran)

        where:
        folder       | separator
        'migrations' | '__'
        'callbacks'  | '__'
        'migrations' | 'a'
    }

    /**
     * A callback configured by its class name, which Flyway loads again when asked for its callbacks.
     */
    void 'a SQL file named like a callback but malformed stays visible to the validation of migration names, which refuses the start'() {
        given:
        migration('V1__owners.sql', 'CREATE TABLE OWNERS (ID INT PRIMARY KEY);')
        Flyway flyway = configure().validateMigrationNaming(true).load()
        flyway.migrate()
        migration('beforeValidate.backup.sql', 'SELECT 1;')
        migration('V2__nick.sql', 'ALTER TABLE OWNERS ADD COLUMN NICK VARCHAR(30);')

        when: 'a start would reject the name'
        flyway.validateWithResult()

        then:
        thrown(FlywayException)

        when:
        DevelopmentMigrations.StartOutcome refused = outcome(flyway)

        then: 'asking refuses the start too, rather than applying the pending migration'
        refused.kind() == DevelopmentMigrations.Kind.REFUSE
        refused.refusal().contains('beforeValidate.backup.sql')
        tables().collect { it.toUpperCase() }.contains('OWNERS')
    }

    static class NamedCallback implements Callback {
        boolean supports(Event event, Context context) { true }
        boolean canHandleInTransaction(Event event, Context context) { true }
        void handle(Event event, Context context) { RECORDED << ('named ' + event) }
        String getCallbackName() { 'named' }
    }

    private FluentConfiguration configure() {
        Flyway.configure().dataSource(url, 'sa', '').locations("filesystem:${directory}")
    }

    private void migration(String name, String sql) {
        Files.writeString(directory.resolve(name), sql)
    }

    private static DevelopmentMigrations.StartOutcome outcome(Flyway flyway) {
        new DevelopmentMigrations(flyway.configuration, false, false).whatAStartWouldDo()
    }

    private List<String> tables() {
        Sql sql = Sql.newInstance(url, 'sa', '')
        try {
            sql.rows("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC'")*.TABLE_NAME
        } finally {
            sql.close()
        }
    }

    @spock.lang.Unroll
    void 'a file under the file system location #location is matched by its name under the root: #name is #matched'() {
        expect:
        DevelopmentMigrations.matchesFileSystemFile(new Location(location), Path.of(*name.split('/'))) == matched

        where:
        location                       | name                          | matched
        'filesystem:*/migrations'      | 'module/migrations/V1__a.sql' | true
        'filesystem:**/db/migration'   | 'app/db/migration/V1__a.sql'  | true
        'filesystem:**/db/migration'   | 'app/db/other/V1__a.sql'      | false
        'filesystem:src/*/db'          | 'main/db/V1__a.sql'           | true
        'filesystem:src/*/db'          | 'main/other/V1__a.sql'        | false
        'filesystem:/var/migrations'   | 'V1__a.sql'                   | true
    }

    @spock.lang.Unroll
    void 'a file under the Windows file system location #location is matched with the backslashes Flyway builds its pattern with: #name is #matched'() {
        given: 'a location parsed as Flyway parses a file system location on Windows'
        Location windows = LocationParser.parseLocation(location, 'classpath:', new WindowsFileSystem())

        expect:
        DevelopmentMigrations.matchesFileSystemFile(windows, Path.of(*name.split('/')), '\\') == matched

        and: 'joined with slashes, as before, it never matches'
        !DevelopmentMigrations.matchesFileSystemFile(windows, Path.of(*name.split('/')), '/')

        where:
        location                       | name                          | matched
        'windowsfs:*/migrations'       | 'module/migrations/V1__a.sql' | true
        'windowsfs:**/db/migration'    | 'app/db/migration/V1__a.sql'  | true
        'windowsfs:**/db/migration'    | 'app/db/other/V1__a.sql'      | false
        'windowsfs:src/*/db'           | 'main/db/V1__a.sql'           | true
        'windowsfs:src/*/db'           | 'main/other/V1__a.sql'        | false
    }

    /**
     * Flyway's file system location handler as it is on Windows: the separator of the platform is a backslash.
     */
    static class WindowsFileSystem implements ReadOnlyLocationHandler {
        @Override
        String getPrefix() { 'windowsfs:' }

        @Override
        Collection<LoadableResource> scanForResources(Location location, Configuration configuration) { [] }

        @Override
        Optional<LoadableResource> getResource(Location location, Configuration configuration) { Optional.empty() }

        @Override
        boolean handlesWildcards() { true }

        @Override
        String getPathSeparator() { '\\' }

        @Override
        String normalizePath(String path) { path.replace('/', '\\') }
    }
}
