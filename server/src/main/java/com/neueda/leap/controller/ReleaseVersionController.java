package com.neueda.leap.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReleaseVersionController {

    private final ReleaseVersion version;

    public ReleaseVersionController(
            @Value("${GIT_SHA:${APP_VERSION:unknown}}") String sha,
            @Value("${RELEASE_ID:unknown}") String releaseId,
            @Value("${RELEASE_DEPLOYED_AT:}") String deployedAt) {
        this.version = new ReleaseVersion(sha, releaseId, deployedAt);
    }

    @GetMapping("/yall/version")
    public ReleaseVersion version() {
        return version;
    }

    public record ReleaseVersion(String sha, String releaseId, String deployedAt) {}
}
