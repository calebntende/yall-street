package com.neueda.leap.migration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class FlywayMigrationMainTest {
    @Test
    void usesOnlyVersionedMigrationsWithoutDevProfile() {
        assertArrayEquals(new String[] {"classpath:db/migration"}, FlywayMigrationMain.locations(null));
        assertArrayEquals(new String[] {"classpath:db/migration"}, FlywayMigrationMain.locations("prod"));
    }

    @Test
    void addsDevSeedLocationLikeTheApplication() {
        assertArrayEquals(new String[] {"classpath:db/migration", "classpath:db/dev"},
                FlywayMigrationMain.locations("aws, dev"));
    }
}
