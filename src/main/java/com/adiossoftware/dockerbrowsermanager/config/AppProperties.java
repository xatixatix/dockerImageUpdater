package com.adiossoftware.dockerbrowsermanager.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        String dockerPath,
        Duration refreshInterval,
        Duration cacheTtl,
        Duration registryCacheTtl,
        @DefaultValue("500") int registryMaxTagPages,
        @DefaultValue("true") boolean probeFloatingTagVersions,
        @DefaultValue("3s") Duration versionProbeTimeout
) {
    public AppProperties {
        if (dockerPath == null || dockerPath.isBlank()) {
            dockerPath = "docker";
        }
        if (refreshInterval == null) {
            refreshInterval = Duration.ofSeconds(30);
        }
        if (cacheTtl == null) {
            cacheTtl = Duration.ofSeconds(20);
        }
        if (registryCacheTtl == null) {
            registryCacheTtl = Duration.ofMinutes(10);
        }
    }
}