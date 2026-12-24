package com.propchk.be.controller;

import com.propchk.be.entity.SystemSettings;
import com.propchk.be.service.SystemSettingsService;
import com.propchk.be.service.WatiService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    private final SystemSettingsService systemSettingsService;
    private final WatiService watiService;

    @Value("${spring.mail.username:}")
    private String smtpUsername;

    @Value("${spring.mail.password:}")
    private String smtpPassword;

    @Value("${wati.api.token:}")
    private String watiApiToken;

    @Value("${zoho.crm.refresh-token:}")
    private String zohoRefreshToken;

    public SettingsController(SystemSettingsService systemSettingsService, WatiService watiService) {
        this.systemSettingsService = systemSettingsService;
        this.watiService = watiService;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> getSettings() {
        return ResponseEntity.ok(buildResponse(systemSettingsService.getSettings()));
    }

    @PutMapping
    public ResponseEntity<Map<String, Object>> updateSettings(@RequestBody Map<String, Object> payload) {
        Boolean emailEnabled = payload.get("emailAutomationEnabled") instanceof Boolean b1 ? b1 : null;
        Boolean whatsappEnabled = payload.get("whatsappAutomationEnabled") instanceof Boolean b2 ? b2 : null;
        Boolean zohoPushEnabled = payload.get("zohoPushEnabled") instanceof Boolean b3 ? b3 : null;
        String updatedBy = payload.get("updatedBy") != null ? String.valueOf(payload.get("updatedBy")) : "Admin";

        SystemSettings saved = systemSettingsService.updateSettings(emailEnabled, whatsappEnabled, zohoPushEnabled, updatedBy);
        return ResponseEntity.ok(buildResponse(saved));
    }

    private Map<String, Object> buildResponse(SystemSettings s) {
        Map<String, Object> res = new HashMap<>();
        res.put("emailAutomationEnabled", s.isEmailAutomationEnabled());
        res.put("whatsappAutomationEnabled", s.isWhatsappAutomationEnabled());
        res.put("zohoPushEnabled", s.isZohoPushEnabled());
        res.put("zohoConfigured", zohoRefreshToken != null && !zohoRefreshToken.isBlank());
        res.put("smtpConfigured", smtpUsername != null && !smtpUsername.isBlank() && smtpPassword != null && !smtpPassword.isBlank());
        res.put("smtpUsername", smtpUsername != null ? smtpUsername : "");
        res.put("watiEnvEnabled", watiService.isEnabled());
        res.put("watiTokenConfigured", watiApiToken != null && !watiApiToken.isBlank());
        res.put("watiApiUrl", watiService.getApiUrl());
        res.put("updatedAt", s.getUpdatedAt() != null ? s.getUpdatedAt().toString() : null);
        res.put("updatedBy", s.getUpdatedBy());
        return res;
    }
}
