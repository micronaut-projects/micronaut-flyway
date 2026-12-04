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
import org.flywaydb.core.api.configuration.ClassicConfiguration;
import org.flywaydb.core.api.configuration.Configuration;
import org.flywaydb.core.api.migration.JavaMigration;
import org.flywaydb.core.api.output.ValidateResult;
import org.flywaydb.core.api.pattern.ValidatePattern;
import org.flywaydb.core.internal.plugin.PluginRegister;
import org.flywaydb.core.internal.scanner.Scanner;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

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
     * may have changed, but without callbacks, since asking runs none of what a start would run, and it finds the
     * migrations with plugins of its own: the plugin that scans the class path keeps what it found, and copied
     * configurations share it. Pending migrations are no failure, as they are none to a start.
     *
     * @return What a start would do
     */
    StartOutcome whatAStartWouldDo() {
        try {
            ClassicConfiguration probe = new ClassicConfiguration(configuration);
            probe.setCallbacks();
            probe.setSkipDefaultCallbacks(true);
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
            List<ValidatePattern> ignored = new ArrayList<>(List.of(configuration.getIgnoreMigrationPatterns()));
            ignored.add(ValidatePattern.fromPattern("*:pending"));
            probe.setIgnoreMigrationPatterns(ignored.toArray(ValidatePattern[]::new));
            Flyway flyway = new Flyway(probe);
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
