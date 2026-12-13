package com.adiossoftware.dockerbrowsermanager.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        String dockerPath,
        Duration refreshInterval,
        Duration cacheTtl,
        Duration registryCacheTtl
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