/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.flyway;

import io.micronaut.core.annotation.Internal;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.Location;
import org.flywaydb.core.api.ResourceProvider;
import org.flywaydb.core.api.callback.Event;
import org.flywaydb.core.api.configuration.ClassicConfiguration;
import org.flywaydb.core.api.configuration.Configuration;
import org.flywaydb.core.api.migration.JavaMigration;
import org.flywaydb.core.api.output.ValidateResult;
import org.flywaydb.core.api.pattern.ValidatePattern;
import org.flywaydb.core.api.resource.LoadableResource;
import org.flywaydb.core.internal.configuration.models.EnvironmentModel;
import org.flywaydb.core.internal.configuration.models.FlywayEnvironmentModel;
import org.flywaydb.core.internal.plugin.PluginRegister;
import org.flywaydb.core.internal.resource.ResourceName;
import org.flywaydb.core.internal.resource.ResourceNameParser;
import org.flywaydb.core.internal.scanner.Scanner;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * The migrations of an enabled data source, which {@link DevelopmentFlywayReloader} asks what a start would do.
 *
 * @param configuration The configuration of its {@link Flyway}
 * @param cleanSchema Whether a start cleans the schema first
 * @param async Whether its migrations run apart from the start
 * @since 8.2.0
 */
@Internal
record DevelopmentMigrations(Configuration configuration, boolean cleanSchema, boolean async) {

    /**
     * Asks a {@link Flyway} of its own. Its configuration is a copy, with the settings of the extensions a customizer
     * may have changed, but without callbacks of any kind, since asking runs none of what a start would run, and it
     * finds the migrations with plugins of its own: the plugin that scans the class path keeps what it found, and
     * copied configurations share it. Pending migrations are no failure, as they are none to a start.
     *
     * @return What a start would do
     */
    StartOutcome whatAStartWouldDo() {
        try {
            ClassicConfiguration probe = new ClassicConfiguration(configuration);
            withoutCallbacks(probe);
            if (probe.getResourceProvider() == null || probe.getJavaMigrationClassProvider() == null) {
                ClassicConfiguration scanning = new ClassicConfiguration(configuration);
                scanning.setPluginRegister(new PluginRegister());
                Scanner<JavaMigration> scanner = new Scanner<>(JavaMigration.class, scanning, scanning.getLocations());
                if (probe.getResourceProvider() == null) {
                    probe.setResourceProvider(scanner);
                }
                if (probe.getJavaMigrationClassProvider() == null) {
                    probe.setJavaMigrationClassProvider(scanner);
                }
            }
            // Flyway runs the script callbacks it finds among the migrations whether or not it skips the default callbacks
            probe.setResourceProvider(new WithoutCallbacks(probe.getResourceProvider(), new ResourceNameParser(probe)));
            List<ValidatePattern> ignored = new ArrayList<>(List.of(configuration.getIgnoreMigrationPatterns()));
            ignored.add(ValidatePattern.fromPattern("*:pending"));
            probe.setIgnoreMigrationPatterns(ignored.toArray(ValidatePattern[]::new));
            Flyway flyway = new Flyway(probe);
            // a Flyway adds the Java callbacks it finds in db/callback on the class path to its configuration
            ((ClassicConfiguration) flyway.getConfiguration()).setCallbacks();
            ValidateResult validation = flyway.validateWithResult();
            if (!validation.validationSuccessful) {
                if (cleanSchema) {
                    // a start cleans the schema first, and applies the migrations as they are now
                    return StartOutcome.APPLY;
                }
                if (configuration.isValidateOnMigrate()) {
                    return StartOutcome.refuse("Flyway refuses the migrations as they are now. Put the applied migration back, and make the change in a new one: "
                        + validation.getAllErrorMessages());
                }
            }
            return flyway.info().pending().length > 0 ? StartOutcome.APPLY : StartOutcome.NOTHING;
        } catch (FlywayException e) {
            // a start would fail the same way, migrations that clash for one
            return StartOutcome.refuse("Flyway cannot resolve the migrations as they are now, so a start would fail: " + e.getMessage());
        }
    }

    /**
     * Removes the callbacks of a configuration: those it holds, those it names by class or location, here or in its
     * environments, which it would load again when asked for its callbacks, and the default ones.
     *
     * @param probe The copy to ask with, whose model is a copy too
     */
    private static void withoutCallbacks(ClassicConfiguration probe) {
        probe.setCallbacks();
        probe.setCallbacksAsClassNames();
        probe.setCallbackLocationsAsStrings();
        probe.setSkipDefaultCallbacks(true);
        Map<String, EnvironmentModel> environments = probe.getModernConfig().getEnvironments();
        if (environments != null) {
            for (EnvironmentModel environment : environments.values()) {
                FlywayEnvironmentModel overrides = environment == null ? null : environment.getFlyway();
                if (overrides != null) {
                    overrides.setCallbacks(null);
                    overrides.setCallbackLocations(null);
                }
            }
        }
    }

    /**
     * Whether a file under a file system location is one of its migrations.
     *
     * @param location The file system location
     * @param relative The path of the file relative to the root of the location
     * @return Whether the location matches it. Flyway builds the pattern of a file system location with the separator
     * of the platform, so the path is joined with it too. A location whose wildcard begins it, such as
     * {@code *}{@code /migrations}, has an empty root, and Flyway matches its paths with no leading separator
     */
    static boolean matchesFileSystemFile(Location location, Path relative) {
        return matchesFileSystemFile(location, relative, File.separator);
    }

    /**
     * Whether a file under a file system location is one of its migrations, with the separator Flyway built the
     * location with.
     *
     * @param location The file system location
     * @param relative The path of the file relative to the root of the location
     * @param separator The separator of the platform
     * @return Whether the location matches it
     */
    static boolean matchesFileSystemFile(Location location, Path relative, String separator) {
        StringBuilder path = new StringBuilder(location.getRootPath());
        for (Path segment : relative) {
            if (!path.isEmpty()) {
                path.append(separator);
            }
            path.append(segment);
        }
        return location.matchesPath(path.toString());
    }

    /**
     * The resources of the migrations without those of callbacks: Flyway turns a script named after a callback event,
     * such as beforeValidate.sh, into a callback. A resource is a callback when Flyway parses its name as one, so a
     * malformed name, such as beforeValidate.backup.sql, stays visible to the validation of migration names.
     *
     * @param resources The resources
     * @param names The parser of resource names, as Flyway configured for the probe
     */
    private record WithoutCallbacks(ResourceProvider resources, ResourceNameParser names) implements ResourceProvider {

        /**
         * The suffixes of the scripts Flyway runs as callbacks, as its script migration resolver has them.
         */
        private static final String[] SCRIPT_SUFFIXES = {".cmd", ".bat", ".ps1", ".py", ".sh", ".bash"};

        @Override
        public @Nullable LoadableResource getResource(String name) {
            return isCallback(name) ? null : resources.getResource(name);
        }

        @Override
        public Collection<LoadableResource> getResources(String prefix, String... suffixes) {
            return resources.getResources(prefix, suffixes).stream()
                .filter(resource -> !isCallback(resource.getFilename()))
                .toList();
        }

        private boolean isCallback(String path) {
            String name = path.substring(path.lastIndexOf('/') + 1);
            // as Flyway finds SQL callbacks, with the SQL migration suffixes, and script callbacks
            return isCallback(names.parse(name)) || isCallback(names.parse(name, SCRIPT_SUFFIXES));
        }

        private static boolean isCallback(ResourceName name) {
            return name.isValid() && Event.fromId(name.getPrefix()) != null;
        }
    }

    /**
     * What a start would do for a data source.
     *
     * @param kind What it would do
     * @param refusal Why Flyway would refuse it, if it would
     */
    record StartOutcome(Kind kind, @Nullable String refusal) {

        static final StartOutcome NOTHING = new StartOutcome(Kind.NOTHING, null);
        static final StartOutcome APPLY = new StartOutcome(Kind.APPLY, null);

        static StartOutcome refuse(String refusal) {
            return new StartOutcome(Kind.REFUSE, refusal);
        }
    }

    /**
     * Apply nothing, apply something, or fail.
     */
    enum Kind {
        NOTHING, APPLY, REFUSE
    }
}
