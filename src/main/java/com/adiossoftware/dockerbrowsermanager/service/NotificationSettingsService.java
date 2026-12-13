package com.adiossoftware.dockerbrowsermanager.service;

import com.adiossoftware.dockerbrowsermanager.dto.NotificationSettings;
import com.adiossoftware.dockerbrowsermanager.dto.SettingsResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

@Service
public class NotificationSettingsService {

    private static final String SELECT_SQL = """
            SELECT email_notifications, email_address, smtp_host, smtp_port,
                   smtp_username, smtp_password, from_email
            FROM app_settings
            WHERE id = 1
            """;

    private final JdbcTemplate jdbcTemplate;

    public NotificationSettingsService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public NotificationSettings get() {
        jdbcTemplate.update("INSERT INTO app_settings (id) VALUES (1) ON CONFLICT (id) DO NOTHING");
        List<NotificationSettings> settings = jdbcTemplate.query(SELECT_SQL, (rs, rowNum) -> new NotificationSettings(
                rs.getBoolean("email_notifications"),
                trimToNull(rs.getString("email_address")),
                trimToNull(rs.getString("smtp_host")),
                rs.getInt("smtp_port"),
                trimToNull(rs.getString("smtp_username")),
                rs.getString("smtp_password"),
                trimToNull(rs.getString("from_email"))
        ));
        return settings.stream().findFirst()
                .orElseGet(() -> new NotificationSettings(false, null, null, 587, null, null, null));
    }

    public SettingsResponse getResponse() {
        NotificationSettings settings = get();
        return new SettingsResponse(
                settings.emailNotifications(),
                settings.emailAddress(),
                settings.smtpHost(),
                settings.smtpPort(),
                settings.smtpUsername(),
                settings.smtpPassword() != null && !settings.smtpPassword().isBlank(),
                settings.fromEmail()
        );
    }

    public void save(NotificationSettings input) {
        NotificationSettings current = get();
        String newUsername = trimToNull(input.smtpUsername());
        String password;
        if (isBlank(input.smtpPassword())) {
            boolean usernameUnchanged = Objects.equals(newUsername, current.smtpUsername());
            password = usernameUnchanged ? current.smtpPassword() : null;
        } else {
            password = input.smtpPassword();
        }
        NotificationSettings effective = new NotificationSettings(
                input.emailNotifications(),
                trimToNull(input.emailAddress()),
                trimToNull(input.smtpHost()),
                input.smtpPort(),
                newUsername,
                password,
                trimToNull(input.fromEmail())
        );
        validate(effective, current);

        jdbcTemplate.update("""
                        INSERT INTO app_settings
                            (id, email_notifications, email_address, smtp_host, smtp_port,
                             smtp_username, smtp_password, from_email, updated_at)
                        VALUES (1, ?, ?, ?, ?, ?, ?, ?, NOW())
                        ON CONFLICT (id) DO UPDATE SET
                            email_notifications = EXCLUDED.email_notifications,
                            email_address = EXCLUDED.email_address,
                            smtp_host = EXCLUDED.smtp_host,
                            smtp_port = EXCLUDED.smtp_port,
                            smtp_username = EXCLUDED.smtp_username,
                            smtp_password = EXCLUDED.smtp_password,
                            from_email = EXCLUDED.from_email,
                            updated_at = NOW()
                        """,
                effective.emailNotifications(),
                effective.emailAddress(),
                effective.smtpHost(),
                effective.smtpPort(),
                effective.smtpUsername(),
                effective.smtpPassword(),
                effective.fromEmail()
        );
    }

    public void validateForTest(NotificationSettings settings) {
        requireEmail(settings.emailAddress(), "Email address");
        requireEmail(settings.fromEmail(), "From email");
        requireNonBlank(settings.smtpHost(), "SMTP host");
        requirePort(settings.smtpPort());

        boolean usernameSet = !isBlank(settings.smtpUsername());
        boolean passwordSet = settings.smtpPassword() != null && !settings.smtpPassword().isBlank();
        if (usernameSet && !passwordSet) {
            throw new IllegalArgumentException("SMTP password is required when a username is set");
        }
        if (!usernameSet && passwordSet) {
            throw new IllegalArgumentException("SMTP username is required when a password is set");
        }
    }

    private void validate(NotificationSettings settings, NotificationSettings current) {
        boolean usernameSet = !isBlank(settings.smtpUsername());
        boolean passwordSet = settings.smtpPassword() != null && !settings.smtpPassword().isBlank();

        if (!usernameSet && passwordSet) {
            throw new IllegalArgumentException("SMTP username is required when a password is set");
        }

        if (!settings.emailNotifications()) {
            return;
        }

        requireEmail(settings.emailAddress(), "Email address");
        requireEmail(settings.fromEmail(), "From email");
        requireNonBlank(settings.smtpHost(), "SMTP host");
        requirePort(settings.smtpPort());

        if (usernameSet && !passwordSet) {
            boolean usernameChanged = current == null || !Objects.equals(current.smtpUsername(), settings.smtpUsername());
            boolean currentPasswordSet = current != null
                    && current.smtpPassword() != null
                    && !current.smtpPassword().isBlank();
            if (usernameChanged || !currentPasswordSet) {
                throw new IllegalArgumentException("SMTP password is required when a username is set");
            }
        }
    }

    private void requireEmail(String value, String field) {
        if (isBlank(value) || !value.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw new IllegalArgumentException(field + " must be a valid email address");
        }
    }

    private void requireNonBlank(String value, String field) {
        if (isBlank(value)) {
            throw new IllegalArgumentException(field + " is required");
        }
    }

    private void requirePort(int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("SMTP port must be between 1 and 65535");
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}