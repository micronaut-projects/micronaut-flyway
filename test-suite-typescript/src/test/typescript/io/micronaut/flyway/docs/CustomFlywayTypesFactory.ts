import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { Factory } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { BaseJavaMigration, Context, JavaMigration } from "java:org.flywaydb.core.api.migration";
// end::imports[]

@Requires({ property: "spec.name", value: "BooksFlywayConfigurationCustomizerTest" })
// tag::clazz[]
@Factory
export class CustomFlywayTypesFactory {

    @Named("books") // <1>
    @Singleton
    booksMigrations(): JavaMigration[] {
        return [new V3__Migrate_books()]; // <2>
    }
}

export class V3__Migrate_books extends BaseJavaMigration { // <3>

    constructor() {
        super();
    }

    override migrate(context: Context): void {
        // Execute migration
    }
}
// end::clazz[]
