package com.adiossoftware.dockerbrowsermanager.dto;

public record NotificationSettings(
        boolean emailNotifications,
        String emailAddress,
        String smtpHost,
        int smtpPort,
        String smtpUsername,
        String smtpPassword,
        String fromEmail
) {
}