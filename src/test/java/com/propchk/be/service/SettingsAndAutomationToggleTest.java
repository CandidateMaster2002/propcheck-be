package com.propchk.be.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.propchk.be.controller.SettingsController;
import com.propchk.be.entity.SystemSettings;
import com.propchk.be.repository.SystemSettingsRepository;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SettingsAndAutomationToggleTest {

    @Test
    void systemSettingsServiceCreatesDefaultsAndUpdates() {
        SystemSettingsRepository repo = mock(SystemSettingsRepository.class);
        when(repo.findById(SystemSettingsService.DEFAULT_ID)).thenReturn(Optional.empty());
        when(repo.save(any(SystemSettings.class))).thenAnswer(inv -> inv.getArgument(0));

        SystemSettingsService service = new SystemSettingsService(repo, mock(JdbcTemplate.class));
        SystemSettings defaults = service.getSettings();
        assertTrue(defaults.isEmailAutomationEnabled());
        assertFalse(defaults.isWhatsappAutomationEnabled());
        assertFalse(defaults.isZohoPushEnabled());

        when(repo.findById(SystemSettingsService.DEFAULT_ID)).thenReturn(Optional.of(defaults));
        SystemSettings updated = service.updateSettings(false, true, true, "Pradeep");
        assertFalse(updated.isEmailAutomationEnabled());
        assertTrue(updated.isWhatsappAutomationEnabled());
        assertTrue(updated.isZohoPushEnabled());
        assertEquals("Pradeep", updated.getUpdatedBy());
    }

    @Test
    void emailServiceRespectsAutomationToggleAndManualOverride() {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        SystemSettingsService settingsService = mock(SystemSettingsService.class);

        EmailService emailService = new EmailService(mailSender, settingsService);
        ReflectionTestUtils.setField(emailService, "fromAddress", "info@propcheck.in");
        ReflectionTestUtils.setField(emailService, "portalUrl", "https://propchck.netlify.app");

        when(settingsService.isEmailAutomationEnabled()).thenReturn(false);
        assertFalse(emailService.sendCustomerWelcomeEmail("a@b.com", "Test", "Prop", "123password"));
        emailService.sendBookingConfirmationEmail("a@b.com", "Test", "Prop", "2026-12-25", "10:00 AM");
        emailService.sendEngineerAssignedEmail("eng@b.com", "Eng", "Test", "Prop", "2026-12-25", "10:00 AM", "9999999999");
        emailService.sendInspectionReportEmail("a@b.com", "Test", "Prop", null, 85, 10L);
        verify(mailSender, never()).send(any(MimeMessage.class));

        assertTrue(emailService.sendCustomerWelcomeEmail("a@b.com", "Test", "Prop", "123password", true));
        verify(mailSender, times(1)).send(any(MimeMessage.class));
    }

    @Test
    void watiServiceRespectsWhatsappAutomationToggle() {
        SystemSettingsService settingsService = mock(SystemSettingsService.class);
        WatiService watiService = new WatiService(new ObjectMapper(), settingsService);
        ReflectionTestUtils.setField(watiService, "watiEnabled", true);
        ReflectionTestUtils.setField(watiService, "watiApiToken", "test-token");
        ReflectionTestUtils.setField(watiService, "watiApiUrl", "https://live-mt-server.wati.io/12103");

        assertTrue(watiService.isConfigured());
        when(settingsService.isWhatsappAutomationEnabled()).thenReturn(false);
        assertFalse(watiService.isAutomationEnabled());

        when(settingsService.isWhatsappAutomationEnabled()).thenReturn(true);
        assertTrue(watiService.isAutomationEnabled());
    }

    @Test
    void settingsControllerReturnsAndUpdatesState() {
        SystemSettingsRepository repo = mock(SystemSettingsRepository.class);
        SystemSettings stored = new SystemSettings(1L, true, false, false, null, "system");
        when(repo.findById(SystemSettingsService.DEFAULT_ID)).thenReturn(Optional.of(stored));
        when(repo.save(any(SystemSettings.class))).thenAnswer(inv -> inv.getArgument(0));

        SystemSettingsService settingsService = new SystemSettingsService(repo, mock(JdbcTemplate.class));
        WatiService watiService = new WatiService(new ObjectMapper(), settingsService);
        SettingsController controller = new SettingsController(settingsService, watiService);
        ReflectionTestUtils.setField(controller, "smtpUsername", "info@propcheck.in");
        ReflectionTestUtils.setField(controller, "smtpPassword", "app-pass");

        ResponseEntity<Map<String, Object>> getRes = controller.getSettings();
        assertEquals(200, getRes.getStatusCode().value());
        assertEquals(true, getRes.getBody().get("emailAutomationEnabled"));
        assertEquals(false, getRes.getBody().get("whatsappAutomationEnabled"));
        assertEquals(false, getRes.getBody().get("zohoPushEnabled"));
        assertEquals(true, getRes.getBody().get("smtpConfigured"));

        ResponseEntity<Map<String, Object>> putRes = controller.updateSettings(Map.of(
                "emailAutomationEnabled", false,
                "whatsappAutomationEnabled", true,
                "zohoPushEnabled", true,
                "updatedBy", "Admin"
        ));
        assertEquals(200, putRes.getStatusCode().value());
        assertEquals(false, putRes.getBody().get("emailAutomationEnabled"));
        assertEquals(true, putRes.getBody().get("whatsappAutomationEnabled"));
        assertEquals(true, putRes.getBody().get("zohoPushEnabled"));
        assertEquals("Admin", putRes.getBody().get("updatedBy"));
    }
}
