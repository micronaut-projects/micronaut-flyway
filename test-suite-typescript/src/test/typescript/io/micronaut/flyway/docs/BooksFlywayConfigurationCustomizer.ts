import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { FlywayConfigurationCustomizer } from "java:io.micronaut.flyway";
import { Named, Singleton } from "java:jakarta.inject";
import { FluentConfiguration } from "java:org.flywaydb.core.api.configuration";
import { JavaMigration } from "java:org.flywaydb.core.api.migration";
// end::imports[]

@Requires({ property: "spec.name", value: "BooksFlywayConfigurationCustomizerTest" })
// tag::clazz[]
@Singleton
export class BooksFlywayConfigurationCustomizer implements FlywayConfigurationCustomizer { // <1>

    constructor(@Named("books") private readonly javaMigrations: JavaMigration[]) { // <2>
    }

    customizeFluentConfiguration(fluentConfiguration: FluentConfiguration): void {
        fluentConfiguration.javaMigrations(...this.javaMigrations); // <3>
    }

    getName(): string {
        return "books";
    }
}
// end::clazz[]
