package com.adiossoftware.dockerbrowsermanager.service;

import com.adiossoftware.dockerbrowsermanager.dto.NotificationSettings;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Properties;

@Service
public class EmailService {

    public void sendNewUpdates(NotificationSettings settings, List<NewUpdate> updates) {
        if (updates.isEmpty()) {
            return;
        }
        StringBuilder body = new StringBuilder("New Docker container updates detected:\n\n");
        for (NewUpdate update : updates) {
            body.append("- ").append(update.name()).append(" (").append(update.image()).append(")\n");
            body.append("  Current: ").append(update.currentTag()).append('\n');
            body.append("  Newest:  ").append(update.newestTag()).append("\n\n");
        }
        send(settings, "Docker Browser Manager: " + updates.size() + " new update(s)", body.toString());
    }

    public void sendTest(NotificationSettings settings) {
        send(settings, "Docker Browser Manager test email",
                "If you can read this, email notifications are configured correctly.");
    }

    public void sendNoUpdates(NotificationSettings settings, int containerCount, List<NewUpdate> updates) {
        StringBuilder body = new StringBuilder("No new container image updates were found.\n\n");
        body.append("Containers checked: ").append(containerCount).append('\n');
        if (updates.isEmpty()) {
            body.append("\nNo available updates were found.\n");
        } else {
            body.append("\nAvailable updates (already notified):\n");
            for (NewUpdate update : updates) {
                body.append("- ").append(update.name()).append(" (").append(update.image()).append(")\n");
                body.append("  Current: ").append(update.currentTag()).append('\n');
                body.append("  Newest:  ").append(update.newestTag()).append("\n\n");
            }
        }
        body.append("This is a status email; no new image versions were detected.\n");
        send(settings, "Docker Browser Manager: no new updates", body.toString());
    }

    private void send(NotificationSettings settings, String subject, String body) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(settings.smtpHost());
        sender.setPort(settings.smtpPort());

        boolean auth = !isBlank(settings.smtpUsername());
        if (auth) {
            sender.setUsername(settings.smtpUsername());
            sender.setPassword(settings.smtpPassword());
        }

        Properties properties = sender.getJavaMailProperties();
        properties.put("mail.smtp.auth", Boolean.toString(auth));
        properties.put("mail.smtp.starttls.enable", Boolean.toString(settings.smtpPort() == 587));
        properties.put("mail.smtp.ssl.enable", Boolean.toString(settings.smtpPort() == 465));
        properties.put("mail.smtp.connectiontimeout", "10000");
        properties.put("mail.smtp.timeout", "10000");
        properties.put("mail.smtp.writetimeout", "10000");

        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(settings.fromEmail());
        message.setTo(settings.emailAddress());
        message.setSubject(subject);
        message.setText(body);
        sender.send(message);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record NewUpdate(String name, String image, String currentTag, String newestTag) {
    }
}