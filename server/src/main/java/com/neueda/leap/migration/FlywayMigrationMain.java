package com.neueda.leap.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.output.MigrateResult;

import java.util.ArrayList;
import java.util.List;

/**
 * Stand-alone Flyway runner used by the deployment pipeline as a one-off ECS task, so production schema changes run once,
 * before the new backend starts, instead of as a side effect of every task boot. It uses the same schema and locations as
 * application.yml, always validates, and exposes no clean/repair/baseline command.
 *
 * <p>Usage: {@code info | validate | migrate}. Connection settings come from DB_URL, DB_USERNAME, DB_PASSWORD and
 * SPRING_PROFILES_ACTIVE (the dev profile adds the db/dev seed location, exactly like the application).
 */
public final class FlywayMigrationMain {
    static final String SCHEMA = "leap_247";

    private FlywayMigrationMain() {
    }

    static String[] locations(String activeProfiles) {
        List<String> locations = new ArrayList<>();
        locations.add("classpath:db/migration");
        if (activeProfiles != null) {
            for (String profile : activeProfiles.split(",")) {
                if (profile.trim().equals("dev")) {
                    locations.add("classpath:db/dev");
                }
            }
        }
        return locations.toArray(String[]::new);
    }

    static Flyway flyway(String url, String user, String password, String profiles) {
        return Flyway.configure()
                .dataSource(url, user, password)
                .schemas(SCHEMA)
                .defaultSchema(SCHEMA)
                .locations(locations(profiles))
                .validateOnMigrate(true)
                .cleanDisabled(true)
                .load();
    }

    public static void main(String[] args) {
        String command = args.length == 0 ? "" : args[0];
        if (!List.of("info", "validate", "migrate").contains(command)) {
            fail("Usage: info | validate | migrate");
        }
        String url = require("DB_URL");
        Flyway flyway = flyway(url, require("DB_USERNAME"), require("DB_PASSWORD"), System.getenv("SPRING_PROFILES_ACTIVE"));

        switch (command) {
            case "info" -> printInfo(flyway);
            case "validate" -> flyway.validate();
            default -> {
                flyway.validate();
                MigrateResult result = flyway.migrate();
                System.out.println("[flyway] applied " + result.migrationsExecuted + " migration(s); schema version "
                        + result.targetSchemaVersion);
                flyway.validate();
            }
        }
        printInfo(flyway);
        MigrationInfo[] pending = flyway.info().pending();
        if (!command.equals("info") && pending.length > 0) {
            fail(pending.length + " migration(s) still pending after " + command);
        }
    }

    private static void printInfo(Flyway flyway) {
        for (MigrationInfo info : flyway.info().all()) {
            System.out.println("[flyway] " + info.getVersion() + " " + info.getDescription() + " " + info.getState());
        }
        MigrationInfo current = flyway.info().current();
        System.out.println("[flyway] current version: " + (current == null ? "none" : current.getVersion()));
    }

    private static String require(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            fail(name + " is not set");
        }
        return value;
    }

    private static void fail(String message) {
        System.err.println("[flyway] ERROR: " + message);
        System.exit(1);
    }
}
