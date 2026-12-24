package com.propchk.be.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.propchk.be.entity.Booking;
import com.propchk.be.entity.Engineer;
import com.propchk.be.entity.Lead;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Service for Wati WhatsApp Business API integration.
 * Supports sending approved template messages, 24h session messages,
 * and fetching approved message templates.
 */
@Service
public class WatiService {

    private static final Logger log = LoggerFactory.getLogger(WatiService.class);
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\{([^{}]+)\\}\\}");

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final SystemSettingsService systemSettingsService;

    @Value("${wati.api.url:https://live-mt-server.wati.io/12103}")
    private String watiApiUrl;

    @Value("${wati.api.token:}")
    private String watiApiToken;

    @Value("${wati.enabled:false}")
    private boolean watiEnabled;

    @Value("${wati.template.welcome:}")
    private String welcomeTemplate;

    @Value("${wati.template.booking-confirmed:}")
    private String bookingConfirmedTemplate;

    @Value("${wati.template.booking-pending:}")
    private String bookingPendingTemplate;

    @Value("${wati.template.engineer-assigned:}")
    private String engineerAssignedTemplate;

    @Value("${wati.template.booking-rescheduled:}")
    private String bookingRescheduledTemplate;

    @Value("${wati.template.booking-postponed:}")
    private String bookingPostponedTemplate;

    @Value("${wati.template.booking-cancelled:}")
    private String bookingCancelledTemplate;

    @Value("${wati.template.inspection-done:}")
    private String inspectionDoneTemplate;

    @Value("${wati.template.report-sent:}")
    private String reportSentTemplate;

    @Value("${portal.frontend.url:https://propchck.netlify.app}")
    private String portalUrl;

    public WatiService(ObjectMapper objectMapper, SystemSettingsService systemSettingsService) {
        this.objectMapper = objectMapper;
        this.systemSettingsService = systemSettingsService;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public boolean isEnabled() {
        return watiEnabled;
    }

    public boolean isConfigured() {
        return watiEnabled && watiApiToken != null && !watiApiToken.trim().isEmpty()
                && watiApiUrl != null && !watiApiUrl.trim().isEmpty();
    }

    public boolean isAutomationEnabled() {
        return isConfigured() && systemSettingsService.isWhatsappAutomationEnabled();
    }

    public String getApiUrl() {
        return watiApiUrl;
    }

    /**
     * Normalizes a phone number into digits with country code (defaults 10-digit Indian numbers to 91).
     */
    public String normalizePhone(String rawPhone) {
        if (rawPhone == null) {
            return "";
        }
        String digits = rawPhone.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) {
            return "";
        }
        if (digits.length() == 10) {
            return "91" + digits;
        }
        if (digits.length() == 11 && digits.startsWith("0")) {
            return "91" + digits.substring(1);
        }
        return digits;
    }

    /**
     * Fetch approved message templates from Wati: GET {wati.api.url}/api/v1/getMessageTemplates
     */
    public Map<String, Object> getMessageTemplates() {
        if (!isConfigured()) {
            return Map.of(
                    "result", false,
                    "configured", false,
                    "error", !watiEnabled ? "Wati integration is disabled (WATI_ENABLED=false)." : "WATI_API_TOKEN is not configured.",
                    "templates", List.of()
            );
        }

        try {
            String baseUrl = trimTrailingSlash(watiApiUrl);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/v1/getMessageTemplates?pageSize=200&pageNumber=1"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + watiApiToken.trim())
                    .header("Accept", "application/json")
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.error("Wati getMessageTemplates failed ({}): {}", response.statusCode(), response.body());
                return Map.of(
                        "result", false,
                        "configured", true,
                        "statusCode", response.statusCode(),
                        "error", "Wati API error (" + response.statusCode() + ")",
                        "templates", List.of()
                );
            }

            Map<String, Object> raw = objectMapper.readValue(response.body(), new TypeReference<>() {});
            Object listObj = raw.get("messageTemplates");
            List<Map<String, Object>> normalized = new ArrayList<>();

            if (listObj instanceof List<?> rawList) {
                for (Object item : rawList) {
                    if (!(item instanceof Map<?, ?> tpl)) continue;
                    String status = String.valueOf(tpl.get("status"));
                    if (!"APPROVED".equalsIgnoreCase(status)) continue;

                    String elementName = tpl.get("elementName") != null ? String.valueOf(tpl.get("elementName")) : "";
                    String bodyText = extractBodyText(tpl);
                    List<String> params = extractPlaceholders(bodyText);

                    Map<String, Object> entry = new HashMap<>();
                    entry.put("elementName", elementName);
                    entry.put("category", tpl.get("category") != null ? String.valueOf(tpl.get("category")) : "");
                    entry.put("language", extractLanguage(tpl));
                    entry.put("status", status);
                    entry.put("body", bodyText);
                    entry.put("parameters", params);
                    normalized.add(entry);
                }
            }

            return Map.of(
                    "result", true,
                    "configured", true,
                    "count", normalized.size(),
                    "templates", normalized
            );
        } catch (Exception e) {
            log.error("Failed to fetch Wati templates: {}", e.getMessage());
            return Map.of(
                    "result", false,
                    "configured", true,
                    "error", "Failed to fetch templates: " + e.getMessage(),
                    "templates", List.of()
            );
        }
    }

    /**
     * Send Template Message: POST {wati.api.url}/api/v1/sendTemplateMessage?whatsappNumber={phone}
     */
    public Map<String, Object> sendTemplateMessage(String rawPhone, String templateName,
                                                     String broadcastName, List<Map<String, String>> parameters) {
        if (!isConfigured()) {
            return Map.of(
                    "result", false,
                    "configured", false,
                    "error", !watiEnabled ? "Wati integration is disabled (WATI_ENABLED=false)." : "WATI_API_TOKEN is not configured."
            );
        }

        String phone = normalizePhone(rawPhone);
        if (phone.isEmpty()) {
            return Map.of("result", false, "error", "Valid WhatsApp phone number is required.");
        }
        if (templateName == null || templateName.trim().isEmpty()) {
            return Map.of("result", false, "error", "template_name is required.");
        }

        try {
            String baseUrl = trimTrailingSlash(watiApiUrl);
            String url = baseUrl + "/api/v1/sendTemplateMessage?whatsappNumber="
                    + URLEncoder.encode(phone, StandardCharsets.UTF_8);

            Map<String, Object> body = new HashMap<>();
            body.put("template_name", templateName.trim());
            body.put("broadcast_name", (broadcastName != null && !broadcastName.trim().isEmpty())
                    ? broadcastName.trim()
                    : "propcheck_" + templateName.trim());
            body.put("parameters", parameters != null ? parameters : Collections.emptyList());

            String json = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + watiApiToken.trim())
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            if (!ok) {
                log.error("Wati sendTemplateMessage failed ({}) for {}: {}", response.statusCode(), phone, response.body());
            } else {
                log.info("Wati template '{}' sent to {}", templateName, phone);
            }

            Map<String, Object> parsed = parseJsonSafe(response.body());
            parsed.putIfAbsent("result", ok);
            parsed.put("statusCode", response.statusCode());
            parsed.put("whatsappNumber", phone);
            return parsed;
        } catch (Exception e) {
            log.error("Error sending Wati template '{}' to {}: {}", templateName, phone, e.getMessage());
            return Map.of("result", false, "error", e.getMessage(), "whatsappNumber", phone);
        }
    }

    /**
     * Send Session Message (within 24h window):
     * POST {wati.api.url}/api/v1/sendSessionMessage/{whatsappNumber}?messageText={encodedText}
     */
    public Map<String, Object> sendSessionMessage(String rawPhone, String messageText) {
        if (!isConfigured()) {
            return Map.of(
                    "result", false,
                    "configured", false,
                    "error", !watiEnabled ? "Wati integration is disabled (WATI_ENABLED=false)." : "WATI_API_TOKEN is not configured."
            );
        }

        String phone = normalizePhone(rawPhone);
        if (phone.isEmpty()) {
            return Map.of("result", false, "error", "Valid WhatsApp phone number is required.");
        }
        if (messageText == null || messageText.trim().isEmpty()) {
            return Map.of("result", false, "error", "messageText is required.");
        }

        try {
            String baseUrl = trimTrailingSlash(watiApiUrl);
            String encodedText = URLEncoder.encode(messageText.trim(), StandardCharsets.UTF_8)
                    .replace("+", "%20");
            String url = baseUrl + "/api/v1/sendSessionMessage/" + phone + "?messageText=" + encodedText;

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + watiApiToken.trim())
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            if (!ok) {
                log.error("Wati sendSessionMessage failed ({}) for {}: {}", response.statusCode(), phone, response.body());
            } else {
                log.info("Wati session message sent to {}", phone);
            }

            Map<String, Object> parsed = parseJsonSafe(response.body());
            parsed.putIfAbsent("result", ok);
            parsed.put("statusCode", response.statusCode());
            parsed.put("whatsappNumber", phone);
            return parsed;
        } catch (Exception e) {
            log.error("Error sending Wati session message to {}: {}", phone, e.getMessage());
            return Map.of("result", false, "error", e.getMessage(), "whatsappNumber", phone);
        }
    }

    // ─── Lifecycle Helpers (no-op unless WATI_ENABLED=true and template configured) ───

    public void notifyWelcomeIfConfigured(Lead lead) {
        if (!isAutomationEnabled() || welcomeTemplate.isBlank() || lead == null || lead.getPhone() == null) return;
        sendTemplateMessage(lead.getPhone(), welcomeTemplate, "propcheck_welcome", buildLeadParams(lead, null, null, null));
    }

    public void notifyBookingCreated(Lead lead, Booking booking) {
        if (!isAutomationEnabled() || lead == null || lead.getPhone() == null || booking == null) return;
        String tpl = "PENDING_APPROVAL".equals(booking.getStatus()) ? bookingPendingTemplate : bookingConfirmedTemplate;
        if (tpl == null || tpl.isBlank()) return;
        sendTemplateMessage(lead.getPhone(), tpl, "propcheck_booking_created", buildLeadParams(lead, booking, null, null));
    }

    public void notifyBookingApproved(Lead lead, Booking booking) {
        if (!isAutomationEnabled() || bookingConfirmedTemplate.isBlank() || lead == null || lead.getPhone() == null) return;
        sendTemplateMessage(lead.getPhone(), bookingConfirmedTemplate, "propcheck_booking_approved", buildLeadParams(lead, booking, null, null));
    }

    public void notifyEngineerAssigned(Lead lead, Booking booking, Engineer engineer) {
        if (!isAutomationEnabled() || engineerAssignedTemplate.isBlank() || lead == null || lead.getPhone() == null) return;
        sendTemplateMessage(lead.getPhone(), engineerAssignedTemplate, "propcheck_engineer_assigned", buildLeadParams(lead, booking, engineer, null));
    }

    public void notifyBookingRescheduled(Lead lead, Booking booking, String oldDate) {
        if (!isAutomationEnabled() || bookingRescheduledTemplate.isBlank() || lead == null || lead.getPhone() == null) return;
        sendTemplateMessage(lead.getPhone(), bookingRescheduledTemplate, "propcheck_booking_rescheduled", buildLeadParams(lead, booking, null, oldDate));
    }

    public void notifyBookingPostponed(Lead lead, Booking booking) {
        if (!isAutomationEnabled() || bookingPostponedTemplate.isBlank() || lead == null || lead.getPhone() == null) return;
        sendTemplateMessage(lead.getPhone(), bookingPostponedTemplate, "propcheck_booking_postponed", buildLeadParams(lead, booking, null, null));
    }

    public void notifyBookingCancelled(Lead lead, Booking booking) {
        if (!isAutomationEnabled() || bookingCancelledTemplate.isBlank() || lead == null || lead.getPhone() == null) return;
        sendTemplateMessage(lead.getPhone(), bookingCancelledTemplate, "propcheck_booking_cancelled", buildLeadParams(lead, booking, null, null));
    }

    public void notifyInspectionDone(Lead lead, Booking booking) {
        if (!isAutomationEnabled() || inspectionDoneTemplate.isBlank() || lead == null || lead.getPhone() == null) return;
        sendTemplateMessage(lead.getPhone(), inspectionDoneTemplate, "propcheck_inspection_done", buildLeadParams(lead, booking, null, null));
    }

    public void notifyReportSent(Lead lead, Booking booking) {
        if (!isAutomationEnabled() || reportSentTemplate.isBlank() || lead == null || lead.getPhone() == null) return;
        sendTemplateMessage(lead.getPhone(), reportSentTemplate, "propcheck_report_sent", buildLeadParams(lead, booking, null, null));
    }

    private List<Map<String, String>> buildLeadParams(Lead lead, Booking booking, Engineer engineer, String oldDate) {
        List<Map<String, String>> params = new ArrayList<>();
        String customerName = lead.getCustomerName() != null ? lead.getCustomerName() : "Customer";
        params.add(Map.of("name", "first_name", "value", customerName));
        params.add(Map.of("name", "customer_name", "value", customerName));

        if (lead.getPhone() != null) {
            String normalized = normalizePhone(lead.getPhone());
            params.add(Map.of("name", "phone", "value", normalized));
            params.add(Map.of("name", "customer_phone", "value", normalized));
        }

        String serviceName = (lead.getInspectionType() != null && !lead.getInspectionType().isBlank())
                ? lead.getInspectionType()
                : "Property Inspection";
        params.add(Map.of("name", "service_name", "value", serviceName));

        String address = buildAddress(lead, booking);
        params.add(Map.of("name", "property_address", "value", address));

        Double amt = lead.getTotalRevenue() != null ? lead.getTotalRevenue() : lead.getInspectionCost();
        params.add(Map.of("name", "total_amount", "value", amt != null ? ("INR " + amt.longValue()) : "Paid"));

        if (booking != null) {
            if (booking.getId() != null) {
                params.add(Map.of("name", "booking_id", "value", String.valueOf(booking.getId())));
            }
            if (booking.getDate() != null) {
                String dateStr = booking.getDate().toString();
                params.add(Map.of("name", "new_date", "value", dateStr));
                params.add(Map.of("name", "booking_date", "value", dateStr));
                params.add(Map.of("name", "completion_date", "value", dateStr));
            }
            String timeStr = booking.getSlotTime() != null ? booking.getSlotTime() : (booking.getSlot() != null ? booking.getSlot() : "Scheduled Slot");
            params.add(Map.of("name", "new_time", "value", timeStr));
            params.add(Map.of("name", "booking_time", "value", timeStr));
            params.add(Map.of("name", "completion_time", "value", timeStr));
            if (booking.getStatus() != null) {
                params.add(Map.of("name", "lead_stage", "value", booking.getStatus()));
            }
        } else {
            params.add(Map.of("name", "completion_date", "value", java.time.LocalDate.now().toString()));
        }

        if (oldDate != null) {
            params.add(Map.of("name", "old_date", "value", oldDate));
            params.add(Map.of("name", "old_time", "value", "Previous Slot"));
        }

        String techName = (engineer != null && engineer.getName() != null)
                ? engineer.getName()
                : (lead.getInspectionDoneBy() != null && !lead.getInspectionDoneBy().isBlank() ? lead.getInspectionDoneBy() : "PropCheck Engineer");
        params.add(Map.of("name", "technician_name", "value", techName));
        params.add(Map.of("name", "technician_phone", "value", "+91 8822 22 8822"));
        params.add(Map.of("name", "report_status", "value", lead.getReportStatus() != null ? lead.getReportStatus() : "Available on Portal"));
        params.add(Map.of("name", "reschedule_reason", "value", "Updated via PropCheck Portal"));
        params.add(Map.of("name", "portal_url", "value", portalUrl));
        if (lead.getEmail() != null) {
            params.add(Map.of("name", "login_email", "value", lead.getEmail().trim()));
        }
        params.add(Map.of("name", "portal_password", "value", "123password"));
        params.add(Map.of("name", "postpone_reason", "value", booking != null && booking.getPostponeReason() != null ? booking.getPostponeReason() : "Postponed via portal"));
        params.add(Map.of("name", "cancel_reason", "value", booking != null && booking.getCancelReason() != null ? booking.getCancelReason() : "Cancelled via portal"));
        return params;
    }

    private String buildAddress(Lead lead, Booking booking) {
        StringBuilder sb = new StringBuilder();
        if (lead.getProjectName() != null && !lead.getProjectName().isBlank()) sb.append(lead.getProjectName().trim());
        if (lead.getFlatNo() != null && !lead.getFlatNo().isBlank()) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append("Unit ").append(lead.getFlatNo().trim());
        }
        String city = (lead.getCity() != null && !lead.getCity().isBlank())
                ? lead.getCity()
                : (booking != null ? booking.getCity() : null);
        if (city != null && !city.isBlank()) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(city.trim());
        }
        return sb.isEmpty() ? "Your Property" : sb.toString();
    }

    private String extractBodyText(Map<?, ?> tpl) {
        if (tpl.get("bodyOriginal") != null) return String.valueOf(tpl.get("bodyOriginal"));
        if (tpl.get("body") != null) return String.valueOf(tpl.get("body"));
        Object components = tpl.get("components");
        if (components instanceof List<?> list) {
            for (Object compObj : list) {
                if (compObj instanceof Map<?, ?> comp && "BODY".equalsIgnoreCase(String.valueOf(comp.get("type")))) {
                    if (comp.get("text") != null) return String.valueOf(comp.get("text"));
                }
            }
        }
        return "";
    }

    private String extractLanguage(Map<?, ?> tpl) {
        Object lang = tpl.get("language");
        if (lang instanceof Map<?, ?> langMap && langMap.get("key") != null) {
            return String.valueOf(langMap.get("key"));
        }
        return lang != null ? String.valueOf(lang) : "";
    }

    private List<String> extractPlaceholders(String text) {
        if (text == null || text.isEmpty()) return List.of();
        Set<String> found = new LinkedHashSet<>();
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(text);
        while (matcher.find()) {
            found.add(matcher.group(1).trim());
        }
        return new ArrayList<>(found);
    }

    private Map<String, Object> parseJsonSafe(String raw) {
        if (raw == null || raw.isBlank()) {
            return new HashMap<>();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<>() {});
        } catch (Exception e) {
            Map<String, Object> fallback = new HashMap<>();
            fallback.put("rawResponse", raw);
            return fallback;
        }
    }

    private String trimTrailingSlash(String url) {
        if (url == null) return "";
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
