package com.adiossoftware.dockerbrowsermanager.web;

import com.adiossoftware.dockerbrowsermanager.dto.NotificationSettings;
import com.adiossoftware.dockerbrowsermanager.dto.SettingsResponse;
import com.adiossoftware.dockerbrowsermanager.service.EmailService;
import com.adiossoftware.dockerbrowsermanager.service.NotificationSettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    private final NotificationSettingsService settingsService;
    private final EmailService emailService;

    public SettingsController(NotificationSettingsService settingsService, EmailService emailService) {
        this.settingsService = settingsService;
        this.emailService = emailService;
    }

    @GetMapping
    public SettingsResponse get() {
        return settingsService.getResponse();
    }

    @PutMapping
    public SettingsResponse save(@RequestBody NotificationSettings request) {
        settingsService.save(request);
        return settingsService.getResponse();
    }

    @PostMapping("/test")
    public ResponseEntity<Map<String, Object>> test() {
        NotificationSettings settings = settingsService.get();
        if (!settings.emailNotifications()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message",
                            "Email notifications are turned off. Enable them in Settings and save before sending a test."));
        }
        try {
            settingsService.validateForTest(settings);
            emailService.sendTest(settings);
            return ResponseEntity.ok(Map.of("message", "Test email sent"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("message", "Test email failed: " + e.getMessage()));
        }
    }
}