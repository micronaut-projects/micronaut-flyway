import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { FlywayConfigurationCustomizer } from "java:io.micronaut.flyway";
import { Qualifiers } from "java:io.micronaut.inject.qualifiers";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Named } from "java:jakarta.inject";
import { DataSource } from "java:javax.sql";
import { Flyway } from "java:org.flywaydb.core";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { BooksFlywayConfigurationCustomizer } from "./BooksFlywayConfigurationCustomizer";

@Property({ name: "spec.name", value: "BooksFlywayConfigurationCustomizerTest" })
@Property({ name: "datasources.books.url", value: "jdbc:h2:mem:booksCustomizerDb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE" })
@Property({ name: "datasources.books.username", value: "sa" })
@Property({ name: "datasources.books.password", value: "" })
@Property({ name: "datasources.books.driver-class-name", value: "org.h2.Driver" })
@Property({ name: "flyway.datasources.books.enabled", value: "true" })
@Property({ name: "flyway.datasources.books.locations", value: "classpath:db/books" })
@MicronautTest({ startApplication: false })
export class BooksFlywayConfigurationCustomizerTest {

    @Inject private readonly applicationContext!: ApplicationContext;

    @Inject @Named("books") private readonly flyway!: Flyway;

    @Inject @Named("books") private readonly dataSource!: DataSource;

    @Test
    theCustomizerReplacesTheDefaultOne(): void {
        const customizer = this.applicationContext.getBean(FlywayConfigurationCustomizer, Qualifiers.byName("books"));

        Assertions.assertTrue(customizer instanceof BooksFlywayConfigurationCustomizer);
        Assertions.assertEquals("books", customizer.getName());
        Assertions.assertEquals(1, this.flyway.getConfiguration().getJavaMigrations().length);
    }

    @Test
    theJavaMigrationSetByTheCustomizerRuns(): void {
        const connection = this.dataSource.getConnection();
        try {
            const resultSet = connection.createStatement().executeQuery(
                `select "version", "description", "success" from "flyway_schema_history" where "version" = '3'`);
            Assertions.assertTrue(resultSet.next());
            Assertions.assertEquals("Migrate books", resultSet.getString("description"));
            Assertions.assertTrue(resultSet.getBoolean("success"));
        } finally {
            connection.close();
        }
    }
}
