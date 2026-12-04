package io.micronaut.flyway

import groovy.sql.Sql
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.callback.Callback
import org.flywaydb.core.api.callback.Context
import org.flywaydb.core.api.callback.Event
import org.flywaydb.core.api.configuration.FluentConfiguration
import org.flywaydb.core.api.migration.baseline.BaselineMigrationConfigurationExtension
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * What development mode asks Flyway before it restarts the application for a migration that changed.
 */
class DevelopmentMigrationsSpec extends Specification {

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
}
