package com.neueda.leap.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ReleaseVersionControllerTest {

    @Test
    void reportsConfiguredReleaseMetadata() {
        ReleaseVersionController controller =
                new ReleaseVersionController("abc123", "release-abc123", "2026-12-16T14:00:00Z");

        assertEquals(
                new ReleaseVersionController.ReleaseVersion("abc123", "release-abc123", "2026-12-16T14:00:00Z"),
                controller.version());
    }
}
