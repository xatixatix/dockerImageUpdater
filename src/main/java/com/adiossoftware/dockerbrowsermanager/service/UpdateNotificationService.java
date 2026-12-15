package com.adiossoftware.dockerbrowsermanager.service;

import com.adiossoftware.dockerbrowsermanager.dto.ContainerItem;
import com.adiossoftware.dockerbrowsermanager.dto.NotificationSettings;
import com.adiossoftware.dockerbrowsermanager.dto.UpdateStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class UpdateNotificationService {

    private static final Logger log = LoggerFactory.getLogger(UpdateNotificationService.class);

    private final JdbcTemplate jdbcTemplate;
    private final NotificationSettingsService settingsService;
    private final EmailService emailService;

    public UpdateNotificationService(
            JdbcTemplate jdbcTemplate,
            NotificationSettingsService settingsService,
            EmailService emailService) {
        this.jdbcTemplate = jdbcTemplate;
        this.settingsService = settingsService;
        this.emailService = emailService;
    }

    public void notifyNewUpdates(List<ContainerItem> containers) {
        NotificationSettings settings = settingsService.get();
        if (!settings.emailNotifications()) {
            long candidates = containers.stream()
                    .filter(container -> container.updateStatus() == UpdateStatus.UPDATE_AVAILABLE)
                    .filter(container -> container.newestDigest() != null && !container.newestDigest().isBlank())
                    .count();
            log.info("Update notifications disabled; skipping {} update candidate(s).", candidates);
            return;
        }

        Map<UpdateKey, List<ContainerItem>> groups = containers.stream()
                .filter(container -> container.updateStatus() == UpdateStatus.UPDATE_AVAILABLE)
                .filter(container -> container.newestDigest() != null && !container.newestDigest().isBlank())
                .collect(Collectors.groupingBy(
                        container -> new UpdateKey(container.image(), container.newestDigest())));

        List<UpdateGroup> newGroups = groups.entrySet().stream()
                .filter(entry -> !isNotified(entry.getKey()))
                .map(entry -> new UpdateGroup(entry.getKey(), entry.getValue()))
                .toList();
        if (newGroups.isEmpty()) {
            log.info("No new update notifications: {} update(s) already notified.", groups.size());
            List<EmailService.NewUpdate> available = groups.values().stream()
                    .flatMap(List::stream)
                    .map(container -> new EmailService.NewUpdate(
                            container.name(), container.image(), container.currentTag(), container.newestTag()))
                    .toList();
            try {
                emailService.sendNoUpdates(settings, containers.size(), available);
                log.info("Sent no-update status notification.");
            } catch (Exception e) {
                log.warn("Unable to send no-update status notification: {}", e.getMessage());
            }
            return;
        }

        log.info("Checking update notifications: {} container(s), {} update(s), {} new.",
                containers.size(), groups.size(), newGroups.size());

        List<EmailService.NewUpdate> updates = newGroups.stream()
                .flatMap(group -> group.items().stream()
                        .map(container -> new EmailService.NewUpdate(
                                container.name(),
                                container.image(),
                                container.currentTag(),
                                container.newestTag())))
                .toList();

        try {
            emailService.sendNewUpdates(settings, updates);
            for (UpdateGroup group : newGroups) {
                markNotified(group.key(), group.items().get(0).newestTag());
            }
            log.info("Sent update notification for {} new image(s)", newGroups.size());
        } catch (Exception e) {
            log.warn("Unable to send update notification: {}", e.getMessage());
        }
    }

    private boolean isNotified(UpdateKey key) {
        Boolean notified = jdbcTemplate.queryForObject(
                """
                        SELECT EXISTS (
                            SELECT 1 FROM docker_update_notification
                            WHERE image = ? AND newest_digest = ?
                        )
                        """,
                Boolean.class,
                key.image(),
                key.newestDigest());
        return Boolean.TRUE.equals(notified);
    }

    private void markNotified(UpdateKey key, String newestTag) {
        jdbcTemplate.update("""
                        INSERT INTO docker_update_notification (image, newest_digest, newest_tag)
                        VALUES (?, ?, ?)
                        ON CONFLICT (image, newest_digest) DO UPDATE SET
                            newest_tag = EXCLUDED.newest_tag,
                            notified_at = NOW()
                        """,
                key.image(),
                key.newestDigest(),
                newestTag);
    }

    private record UpdateKey(String image, String newestDigest) {
    }

    private record UpdateGroup(UpdateKey key, List<ContainerItem> items) {
    }
}