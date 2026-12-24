package com.propchk.be.service;

import com.propchk.be.entity.Lead;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Pushes portal lead/booking/report/remarks updates back to Zoho CRM
 * when Admin enables "Zoho CRM Two-Way Push" in Settings.
 */
@Service
public class ZohoWriteBackService {

    private static final Logger log = LoggerFactory.getLogger(ZohoWriteBackService.class);
    private static final String ZOHO_LEADS_URL = "https://www.zohoapis.in/crm/v6/Leads/";

    private final SystemSettingsService systemSettingsService;
    private final ZohoTokenService zohoTokenService;
    private final RestTemplate restTemplate;

    @Value("${zoho.crm.refresh-token:}")
    private String zohoRefreshToken;

    public ZohoWriteBackService(SystemSettingsService systemSettingsService,
                                ZohoTokenService zohoTokenService,
                                RestTemplate restTemplate) {
        this.systemSettingsService = systemSettingsService;
        this.zohoTokenService = zohoTokenService;
        this.restTemplate = restTemplate;
    }

    public void pushLeadUpdateAsync(Lead lead) {
        if (lead == null || lead.getZohoLeadId() == null || lead.getZohoLeadId().isBlank()) {
            return;
        }
        if (!systemSettingsService.isZohoPushEnabled()) {
            return;
        }
        if (zohoRefreshToken == null || zohoRefreshToken.isBlank()) {
            log.warn("Skipping Zoho push for lead {}: Zoho refresh token not configured", lead.getId());
            return;
        }

        // Snapshot fields before async execution
        String zohoId = lead.getZohoLeadId().trim();
        Map<String, Object> fields = new HashMap<>();
        putIfNotNull(fields, "Scheduled_date_and_time_of_inspection", lead.getInspectionDateAndTime());
        putIfNotNull(fields, "Inspected_By", lead.getInspectionDoneBy());
        putIfNotNull(fields, "Remarks", lead.getRemarks());
        putIfNotNull(fields, "Inspection_Report_Sent", lead.getReportStatus());
        putIfNotNull(fields, "Inspection_Report_URL", lead.getReportUrl());
        putIfNotNull(fields, "Report_Sent_Date", lead.getReportSentDate());
        putIfNotNull(fields, "Re_Inspection_Date_Time", lead.getReInspectionDateAndTime());
        putIfNotNull(fields, "Re_Inspection_Report_Sent", lead.getReInspectionReportSent());
        putIfNotNull(fields, "Re_Inspection_Report_Sent_Date", lead.getReInspectionReportSentDate());
        putIfNotNull(fields, "Re_Inspection_Report_URL", lead.getReInspectionReportUrl());

        if (fields.isEmpty()) {
            return;
        }

        CompletableFuture.runAsync(() -> {
            try {
                String token = zohoTokenService.getAccessToken();
                HttpHeaders headers = new HttpHeaders();
                headers.set("Authorization", "Zoho-oauthtoken " + token);
                headers.setContentType(MediaType.APPLICATION_JSON);

                Map<String, Object> body = Map.of("data", List.of(fields));
                HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);

                ResponseEntity<String> res = restTemplate.exchange(
                        ZOHO_LEADS_URL + zohoId,
                        HttpMethod.PUT,
                        entity,
                        String.class
                );
                log.info("Pushed portal update to Zoho Lead {} (HTTP {})", zohoId, res.getStatusCode().value());
            } catch (Exception e) {
                log.error("Failed to push update to Zoho Lead {}: {}", zohoId, e.getMessage());
            }
        });
    }

    private void putIfNotNull(Map<String, Object> map, String key, String value) {
        if (value != null) {
            map.put(key, value);
        }
    }
}
