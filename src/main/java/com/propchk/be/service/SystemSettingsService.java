package com.propchk.be.service;

import com.propchk.be.entity.SystemSettings;
import com.propchk.be.repository.SystemSettingsRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
public class SystemSettingsService {

    public static final Long DEFAULT_ID = 1L;

    private final SystemSettingsRepository repository;

    public SystemSettingsService(SystemSettingsRepository repository) {
        this.repository = repository;
    }

    public SystemSettings getSettings() {
        return repository.findById(DEFAULT_ID).orElseGet(() -> {
            SystemSettings defaults = new SystemSettings();
            defaults.setId(DEFAULT_ID);
            defaults.setEmailAutomationEnabled(true);
            defaults.setWhatsappAutomationEnabled(false);
            defaults.setZohoPushEnabled(false);
            defaults.setUpdatedAt(Instant.now());
            defaults.setUpdatedBy("system");
            return repository.save(defaults);
        });
    }

    public boolean isEmailAutomationEnabled() {
        return getSettings().isEmailAutomationEnabled();
    }

    public boolean isWhatsappAutomationEnabled() {
        return getSettings().isWhatsappAutomationEnabled();
    }

    public boolean isZohoPushEnabled() {
        return getSettings().isZohoPushEnabled();
    }

    public SystemSettings updateSettings(Boolean emailAutomationEnabled,
                                         Boolean whatsappAutomationEnabled,
                                         Boolean zohoPushEnabled,
                                         String updatedBy) {
        SystemSettings settings = getSettings();
        if (emailAutomationEnabled != null) {
            settings.setEmailAutomationEnabled(emailAutomationEnabled);
        }
        if (whatsappAutomationEnabled != null) {
            settings.setWhatsappAutomationEnabled(whatsappAutomationEnabled);
        }
        if (zohoPushEnabled != null) {
            settings.setZohoPushEnabled(zohoPushEnabled);
        }
        settings.setUpdatedAt(Instant.now());
        if (updatedBy != null && !updatedBy.isBlank()) {
            settings.setUpdatedBy(updatedBy.trim());
        }
        return repository.save(settings);
    }
}
