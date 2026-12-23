package com.propchk.be.controller;

import com.propchk.be.entity.Lead;
import com.propchk.be.repository.LeadRepository;
import com.propchk.be.service.WatiService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/wati")
public class WatiController {

    private final WatiService watiService;
    private final LeadRepository leadRepository;

    public WatiController(WatiService watiService, LeadRepository leadRepository) {
        this.watiService = watiService;
        this.leadRepository = leadRepository;
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getStatus() {
        return ResponseEntity.ok(Map.of(
                "enabled", watiService.isEnabled(),
                "configured", watiService.isConfigured(),
                "apiUrl", watiService.getApiUrl()
        ));
    }

    @GetMapping("/templates")
    public ResponseEntity<Map<String, Object>> getTemplates() {
        Map<String, Object> result = watiService.getMessageTemplates();
        return ResponseEntity.ok(result);
    }

    @PostMapping("/send-template")
    @SuppressWarnings("unchecked")
    public ResponseEntity<?> sendTemplate(@RequestBody Map<String, Object> payload) {
        String phone = resolvePhone(payload);
        if (phone == null || phone.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "result", false,
                    "error", "Phone number or valid leadId with phone is required"
            ));
        }

        String templateName = payload.get("templateName") != null
                ? String.valueOf(payload.get("templateName"))
                : (payload.get("template_name") != null ? String.valueOf(payload.get("template_name")) : null);
        String broadcastName = payload.get("broadcastName") != null
                ? String.valueOf(payload.get("broadcastName"))
                : (payload.get("broadcast_name") != null ? String.valueOf(payload.get("broadcast_name")) : null);

        List<Map<String, String>> parameters = payload.get("parameters") instanceof List<?> list
                ? (List<Map<String, String>>) list
                : List.of();

        Map<String, Object> response = watiService.sendTemplateMessage(phone, templateName, broadcastName, parameters);
        boolean ok = Boolean.TRUE.equals(response.get("result"));
        return ok ? ResponseEntity.ok(response) : ResponseEntity.badRequest().body(response);
    }

    @PostMapping("/send-session")
    public ResponseEntity<?> sendSession(@RequestBody Map<String, Object> payload) {
        String phone = resolvePhone(payload);
        if (phone == null || phone.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "result", false,
                    "error", "Phone number or valid leadId with phone is required"
            ));
        }

        String messageText = payload.get("messageText") != null
                ? String.valueOf(payload.get("messageText"))
                : (payload.get("message") != null ? String.valueOf(payload.get("message")) : null);

        Map<String, Object> response = watiService.sendSessionMessage(phone, messageText);
        boolean ok = Boolean.TRUE.equals(response.get("result"));
        return ok ? ResponseEntity.ok(response) : ResponseEntity.badRequest().body(response);
    }

    private String resolvePhone(Map<String, Object> payload) {
        Object phoneObj = payload.get("phone");
        if (phoneObj != null && !String.valueOf(phoneObj).trim().isEmpty()) {
            return String.valueOf(phoneObj).trim();
        }
        Object leadIdObj = payload.get("leadId");
        if (leadIdObj != null) {
            try {
                Long leadId = Long.valueOf(String.valueOf(leadIdObj));
                return leadRepository.findById(leadId).map(Lead::getPhone).orElse(null);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
