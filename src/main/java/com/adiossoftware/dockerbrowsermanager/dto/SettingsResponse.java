package com.adiossoftware.dockerbrowsermanager.dto;

public record SettingsResponse(
        boolean emailNotifications,
        String emailAddress,
        String smtpHost,
        int smtpPort,
        String smtpUsername,
        boolean smtpPasswordSet,
        String fromEmail
) {
}