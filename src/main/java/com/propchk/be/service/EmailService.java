package com.propchk.be.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

@Service
public class EmailService {

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);

    private final JavaMailSender mailSender;
    private final SystemSettingsService systemSettingsService;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    @Value("${spring.mail.username:noreply@propcheck.in}")
    private String fromAddress;

    @Value("${portal.frontend.url:https://propchck.netlify.app}")
    private String portalUrl;

    @Value("${email.relay.url:}")
    private String emailRelayUrl;

    @Value("${email.relay.secret:propchk_mail_2026}")
    private String emailRelaySecret;

    @Value("${brevo.api.key:}")
    private String brevoApiKey;

    @Value("${brevo.sender.email:info@propcheck.in}")
    private String brevoSenderEmail;

    public EmailService(JavaMailSender mailSender, SystemSettingsService systemSettingsService) {
        this.mailSender = mailSender;
        this.systemSettingsService = systemSettingsService;
        this.objectMapper = new ObjectMapper();
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * Sends a welcome email to a newly registered customer.
     */
    public void sendCustomerWelcomeEmail(String toEmail, String toName, String propertyAddress) {
        sendCustomerWelcomeEmail(toEmail, toName, propertyAddress, null);
    }

    /**
     * Sends a welcome & portal credentials email to a customer.
     *
     * @return true if sent successfully, false otherwise
     */
    public boolean sendCustomerWelcomeEmail(String toEmail, String toName, String propertyAddress, String portalPassword) {
        return sendCustomerWelcomeEmail(toEmail, toName, propertyAddress, portalPassword, false);
    }

    /**
     * Sends a welcome & portal credentials email to a customer.
     *
     * @param manualOverride if true, sends even when automatic email automation is toggled off
     * @return true if sent successfully, false otherwise
     */
    public boolean sendCustomerWelcomeEmail(String toEmail, String toName, String propertyAddress, String portalPassword, boolean manualOverride) {
        if (!manualOverride && !systemSettingsService.isEmailAutomationEnabled()) {
            log.info("Skipping automated welcome email to {} (email automation disabled in Settings)", toEmail);
            return false;
        }
        if (toEmail == null || toEmail.trim().isEmpty()) {
            log.warn("Cannot send welcome email: recipient email is missing");
            return false;
        }
        String htmlBody = buildWelcomeHtml(toName, propertyAddress, toEmail.trim(), portalPassword);
        return dispatchEmail(
                toEmail.trim(),
                "Welcome to PropCheck – Your Customer Portal Login Details",
                htmlBody,
                "PropCheck Team"
        );
    }

    /**
     * Sends a booking confirmation email with the 6 PM cutoff notice.
     */
    public void sendBookingConfirmationEmail(String toEmail, String toName,
                                              String propertyAddress,
                                              String inspectionDate, String inspectionTime) {
        sendBookingStatusEmail(
                toEmail,
                "Booking Confirmed – PropCheck Inspection on " + inspectionDate,
                "Booking Confirmed",
                "Confirmed",
                "#dcfce7",
                "#166534",
                "Dear <strong>" + escapeHtml(toName != null ? toName : "Homeowner") + "</strong>,<br/><br/>Your property inspection has been successfully booked. Here are your details:",
                propertyAddress,
                inspectionDate,
                inspectionTime,
                true
        );
    }

    /**
     * Sends a booking received (pending approval) email.
     */
    public void sendBookingPendingEmail(String toEmail, String toName,
                                        String propertyAddress,
                                        String inspectionDate, String inspectionTime) {
        sendBookingStatusEmail(
                toEmail,
                "Inspection Request Received – PropCheck (" + inspectionDate + ")",
                "Inspection Request Received",
                "Pending Approval",
                "#fef3c7",
                "#92400e",
                "Dear <strong>" + escapeHtml(toName != null ? toName : "Homeowner") + "</strong>,<br/><br/>We have received your inspection booking request. Our team will review and confirm your slot shortly.",
                propertyAddress,
                inspectionDate,
                inspectionTime,
                false
        );
    }

    /**
     * Sends a generic booking lifecycle update email (rescheduled, postponed, cancelled, inspection done).
     */
    public void sendBookingStatusEmail(String toEmail, String subject, String heading,
                                       String badgeText, String badgeBg, String badgeColor,
                                       String introHtml, String propertyAddress,
                                       String inspectionDate, String inspectionTime,
                                       boolean includeCutoffNotice) {
        if (!systemSettingsService.isEmailAutomationEnabled()) {
            log.info("Skipping automated booking email '{}' to {} (email automation disabled in Settings)", heading, toEmail);
            return;
        }
        if (toEmail == null || toEmail.trim().isEmpty()) {
            log.warn("Cannot send booking status email '{}': recipient email is missing", heading);
            return;
        }
        String htmlBody = buildBookingStatusHtml(heading, badgeText, badgeBg, badgeColor,
                introHtml, propertyAddress, inspectionDate, inspectionTime, includeCutoffNotice);
        dispatchEmail(toEmail.trim(), subject, htmlBody, "PropCheck Team");
    }

    /**
     * Notifies an assigned engineer of their inspection assignment.
     */
    public void sendEngineerAssignedEmail(String engineerEmail, String engineerName,
                                          String customerName, String propertyAddress,
                                          String inspectionDate, String inspectionTime,
                                          String customerPhone) {
        if (!systemSettingsService.isEmailAutomationEnabled()) {
            log.info("Skipping automated engineer assignment email to {} (email automation disabled in Settings)", engineerEmail);
            return;
        }
        if (engineerEmail == null || engineerEmail.trim().isEmpty()) {
            return;
        }
        String htmlBody = "<!DOCTYPE html><html><body style='font-family:Arial,sans-serif;color:#333;'>"
                + "<div style='max-width:600px;margin:auto;padding:24px;border:1px solid #e5e7eb;border-radius:8px;'>"
                + "<h2 style='color:#1d4ed8;'>New Inspection Assigned</h2>"
                + "<p>Hi <strong>" + escapeHtml(engineerName != null ? engineerName : "Engineer") + "</strong>,</p>"
                + "<p>You have been assigned to a property inspection. Please review the details below:</p>"
                + "<table style='width:100%;border-collapse:collapse;margin:16px 0;'>"
                + "<tr><td style='padding:8px;background:#f3f4f6;font-weight:bold;width:40%;'>Customer</td>"
                + "<td style='padding:8px;'>" + escapeHtml(customerName != null ? customerName : "N/A") + "</td></tr>"
                + "<tr><td style='padding:8px;background:#f3f4f6;font-weight:bold;'>Phone</td>"
                + "<td style='padding:8px;'>" + escapeHtml(customerPhone != null ? customerPhone : "N/A") + "</td></tr>"
                + "<tr><td style='padding:8px;background:#f3f4f6;font-weight:bold;'>Property</td>"
                + "<td style='padding:8px;'>" + escapeHtml(propertyAddress != null ? propertyAddress : "N/A") + "</td></tr>"
                + "<tr><td style='padding:8px;background:#f3f4f6;font-weight:bold;'>Date &amp; Time</td>"
                + "<td style='padding:8px;'>" + escapeHtml(inspectionDate) + " at " + escapeHtml(inspectionTime) + "</td></tr>"
                + "</table>"
                + "<p>Please open the <strong>PropCheck Inspector App</strong> to view the checklist and complete the inspection.</p>"
                + "<hr style='margin:24px 0;border:none;border-top:1px solid #e5e7eb;'/>"
                + "<p style='font-size:12px;color:#9ca3af;'>PropCheck Operations</p>"
                + "</div></body></html>";

        dispatchEmail(
                engineerEmail.trim(),
                "New Inspection Assigned – " + inspectionDate + " (" + inspectionTime + ")",
                htmlBody,
                "PropCheck Operations"
        );
    }

    /**
     * Sends the final Inspection Report email to the customer with direct portal access link.
     */
    public void sendInspectionReportEmail(String toEmail, String toName, String propertyAddress, String reportUrl, Integer insScore) {
        sendInspectionReportEmail(toEmail, toName, propertyAddress, reportUrl, insScore, null);
    }

    public void sendInspectionReportEmail(String toEmail, String toName, String propertyAddress, String reportUrl, Integer insScore, Long bookingId) {
        if (!systemSettingsService.isEmailAutomationEnabled()) {
            log.info("Skipping automated inspection report email to {} (email automation disabled in Settings)", toEmail);
            return;
        }
        if (toEmail == null || toEmail.trim().isEmpty()) {
            log.warn("Cannot send inspection report email: recipient email is missing");
            return;
        }
        String effectiveUrl = (reportUrl != null && !reportUrl.trim().isEmpty())
                ? reportUrl.trim()
                : (bookingId != null ? (portalUrl + "/reports/" + bookingId) : (portalUrl + "/my-bookings"));

        String htmlBody = buildReportHtml(toName, propertyAddress, effectiveUrl, insScore);
        dispatchEmail(
                toEmail.trim(),
                "Your PropCheck Inspection Report is Ready – " + (propertyAddress != null ? propertyAddress : "Property"),
                htmlBody,
                "PropCheck Quality Team"
        );
    }

    private boolean dispatchEmail(String toEmail, String subject, String htmlBody, String senderName) {
        if (brevoApiKey != null && !brevoApiKey.trim().isEmpty()) {
            try {
                String senderEmail = (brevoSenderEmail != null && !brevoSenderEmail.trim().isEmpty())
                        ? brevoSenderEmail.trim()
                        : fromAddress;
                String json = objectMapper.writeValueAsString(Map.of(
                        "sender", Map.of("name", senderName, "email", senderEmail),
                        "to", java.util.List.of(Map.of("email", toEmail)),
                        "subject", subject,
                        "htmlContent", htmlBody
                ));
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create("https://api.brevo.com/v3/smtp/email"))
                        .timeout(Duration.ofSeconds(15))
                        .header("api-key", brevoApiKey.trim())
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    log.info("Email '{}' sent via Brevo API to {}", subject, toEmail);
                    return true;
                }
                log.error("Brevo API returned {} for {}: {}", resp.statusCode(), toEmail, resp.body());
                return false;
            } catch (Exception e) {
                log.error("Brevo API failed for {}: {}", toEmail, e.getMessage());
                return false;
            }
        }

        if (emailRelayUrl != null && !emailRelayUrl.trim().isEmpty()) {
            try {
                String json = objectMapper.writeValueAsString(Map.of(
                        "secret", emailRelaySecret != null ? emailRelaySecret : "",
                        "to", toEmail,
                        "subject", subject,
                        "htmlBody", htmlBody,
                        "senderName", senderName
                ));
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(emailRelayUrl.trim()))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    log.info("Email '{}' sent via HTTPS relay to {}", subject, toEmail);
                    return true;
                }
                log.error("HTTPS email relay returned {} for {}: {}", resp.statusCode(), toEmail, resp.body());
                return false;
            } catch (Exception e) {
                log.error("HTTPS email relay failed for {}: {}", toEmail, e.getMessage());
                return false;
            }
        }

        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(fromAddress, senderName);
            helper.setTo(toEmail);
            helper.setSubject(subject);
            helper.setText(htmlBody, true);
            mailSender.send(message);
            log.info("Email '{}' sent via SMTP to {}", subject, toEmail);
            return true;
        } catch (MailException | MessagingException e) {
            log.error("Failed to send email '{}' to {}: {}", subject, toEmail, e.getMessage());
            return false;
        } catch (Exception e) {
            log.error("Unexpected error sending email '{}' to {}: {}", subject, toEmail, e.getMessage());
            return false;
        }
    }

    // ─── HTML Builders ───────────────────────────────────────────────────────

    private String buildWelcomeHtml(String name, String propertyAddress, String loginEmail, String portalPassword) {
        String credentialsBlock = "";
        if (portalPassword != null && !portalPassword.trim().isEmpty()) {
            credentialsBlock = "<div style='background:#eff6ff;border:1px solid #bfdbfe;border-radius:6px;padding:14px;margin:20px 0;'>"
                    + "<div style='font-weight:bold;color:#1e40af;margin-bottom:8px;'>Your Customer Portal Login Credentials</div>"
                    + "<p style='margin:4px 0;'><strong>Portal URL:</strong> <a href='" + portalUrl + "'>" + portalUrl + "</a></p>"
                    + "<p style='margin:4px 0;'><strong>Email:</strong> " + escapeHtml(loginEmail) + "</p>"
                    + "<p style='margin:4px 0;'><strong>Password:</strong> <code>" + escapeHtml(portalPassword) + "</code></p>"
                    + "</div>"
                    + "<div style='text-align:center;margin:24px 0;'>"
                    + "<a href='" + portalUrl + "' style='background:#2563eb;color:#ffffff;text-decoration:none;font-weight:bold;font-size:15px;padding:12px 24px;border-radius:6px;display:inline-block;'>Log In to PropCheck Portal</a>"
                    + "</div>";
        }
        String propertyBlock = (propertyAddress != null && !propertyAddress.trim().isEmpty())
                ? "<blockquote style='background:#f3f4f6;padding:12px;border-left:4px solid #1d4ed8;margin:16px 0;'>"
                  + "<strong>" + escapeHtml(propertyAddress) + "</strong></blockquote>"
                : "";

        return "<!DOCTYPE html><html><body style='font-family:Arial,sans-serif;color:#333;'>"
                + "<div style='max-width:600px;margin:auto;padding:24px;border:1px solid #e5e7eb;border-radius:8px;'>"
                + "<h2 style='color:#1d4ed8;'>Welcome to PropCheck!</h2>"
                + "<p>Dear <strong>" + escapeHtml(name != null ? name : "Customer") + "</strong>,</p>"
                + "<p>Thank you for choosing <strong>PropCheck</strong> for your property inspection.</p>"
                + propertyBlock
                + credentialsBlock
                + "<p>You can track your inspection schedule, status, and download your final report directly from the portal.</p>"
                + "<p style='margin-top:24px;'>If you have any questions, please contact us at "
                + "<a href='mailto:support@propcheck.in'>support@propcheck.in</a>.</p>"
                + "<hr style='margin:24px 0;border:none;border-top:1px solid #e5e7eb;'/>"
                + "<p style='font-size:12px;color:#9ca3af;'>PropCheck | Quality Property Inspections</p>"
                + "</div></body></html>";
    }

    private String buildReportHtml(String name, String propertyAddress, String reportUrl, Integer insScore) {
        String scoreDisplay = insScore != null ? (insScore + "%") : "Verified";
        String viewUrl = (reportUrl != null && !reportUrl.trim().isEmpty()) ? reportUrl : (portalUrl + "/my-bookings");

        return "<!DOCTYPE html><html><body style='font-family:Arial,sans-serif;color:#333;margin:0;padding:20px;'>"
                + "<div style='max-width:620px;margin:auto;padding:24px;border:1px solid #e5e7eb;border-radius:8px;background:#ffffff;'>"
                + "<div style='text-align:center;padding-bottom:16px;border-bottom:2px solid #2563eb;'>"
                + "<h2 style='color:#1d4ed8;margin:0;'>PropCheck Quality Audit</h2>"
                + "<p style='color:#6b7280;margin:4px 0 0;'>Official Property Inspection Report</p>"
                + "</div>"
                + "<p style='margin-top:20px;'>Dear <strong>" + escapeHtml(name != null ? name : "Homeowner") + "</strong>,</p>"
                + "<p>We are pleased to inform you that the comprehensive quality audit for your property has been completed and verified by our quality validation team.</p>"
                + "<table style='width:100%;border-collapse:collapse;margin:20px 0;background:#f8fafc;border-radius:6px;overflow:hidden;'>"
                + "<tr><td style='padding:12px;border-bottom:1px solid #e2e8f0;font-weight:bold;color:#475569;width:35%;'>Property</td>"
                + "<td style='padding:12px;border-bottom:1px solid #e2e8f0;font-weight:600;color:#0f172a;'>" + escapeHtml(propertyAddress != null ? propertyAddress : "N/A") + "</td></tr>"
                + "<tr><td style='padding:12px;border-bottom:1px solid #e2e8f0;font-weight:bold;color:#475569;'>Quality Rating Score</td>"
                + "<td style='padding:12px;border-bottom:1px solid #e2e8f0;'><span style='background:#dbeafe;color:#1e40af;font-weight:bold;padding:4px 10px;border-radius:12px;'>" + scoreDisplay + " Satisfactory</span></td></tr>"
                + "<tr><td style='padding:12px;font-weight:bold;color:#475569;'>Status</td>"
                + "<td style='padding:12px;'><span style='background:#dcfce7;color:#166534;font-weight:bold;padding:4px 10px;border-radius:12px;'>Audit Passed &amp; Verified</span></td></tr>"
                + "</table>"
                + "<div style='text-align:center;margin:30px 0;'>"
                + "<a href='" + viewUrl + "' style='background:#2563eb;color:#ffffff;text-decoration:none;font-weight:bold;font-size:16px;padding:14px 28px;border-radius:6px;display:inline-block;'>📋 View Full Inspection Report</a>"
                + "</div>"
                + "<p style='color:#64748b;font-size:14px;line-height:1.5;'>You can view detailed space-by-space observations, snag photographs, severity ratings, and material checks directly in your customer portal.</p>"
                + "<hr style='margin:24px 0;border:none;border-top:1px solid #e5e7eb;'/>"
                + "<p style='font-size:12px;color:#94a3b8;margin:0;'>PropCheck Inspection Services | Customer Support: support@propcheck.in</p>"
                + "</div></body></html>";
    }

    private String buildBookingStatusHtml(String heading, String badgeText, String badgeBg, String badgeColor,
                                          String introHtml, String propertyAddress,
                                          String inspectionDate, String inspectionTime,
                                          boolean includeCutoffNotice) {
        String cutoffBlock = includeCutoffNotice
                ? "<div style='background:#fef3c7;border:1px solid #f59e0b;border-radius:6px;padding:14px;margin:20px 0;'>"
                  + "<strong>&#9888; Important Notice:</strong><br/>"
                  + "If you need to reschedule or cancel your inspection, please communicate with us "
                  + "<strong>before 6:00 PM on the day prior to your scheduled inspection</strong>. "
                  + "Requests received after this cutoff cannot be guaranteed."
                  + "</div>"
                : "";

        return "<!DOCTYPE html><html><body style='font-family:Arial,sans-serif;color:#333;'>"
                + "<div style='max-width:600px;margin:auto;padding:24px;border:1px solid #e5e7eb;border-radius:8px;'>"
                + "<div style='display:flex;justify-content:space-between;align-items:center;'>"
                + "<h2 style='color:#1d4ed8;margin:0;'>" + escapeHtml(heading) + " – PropCheck</h2>"
                + "<span style='background:" + badgeBg + ";color:" + badgeColor + ";padding:4px 10px;border-radius:12px;font-size:12px;font-weight:bold;'>"
                + escapeHtml(badgeText) + "</span>"
                + "</div>"
                + "<p style='margin-top:16px;'>" + introHtml + "</p>"
                + "<table style='width:100%;border-collapse:collapse;margin:16px 0;'>"
                + "<tr><td style='padding:8px;background:#f3f4f6;font-weight:bold;width:40%;'>Property</td>"
                + "<td style='padding:8px;'>" + escapeHtml(propertyAddress != null ? propertyAddress : "N/A") + "</td></tr>"
                + "<tr><td style='padding:8px;background:#f3f4f6;font-weight:bold;'>Inspection Date</td>"
                + "<td style='padding:8px;'>" + escapeHtml(inspectionDate != null ? inspectionDate : "N/A") + "</td></tr>"
                + "<tr><td style='padding:8px;background:#f3f4f6;font-weight:bold;'>Time Slot</td>"
                + "<td style='padding:8px;'>" + escapeHtml(inspectionTime != null ? inspectionTime : "N/A") + "</td></tr>"
                + "</table>"
                + cutoffBlock
                + "<p>You can manage your booking anytime at "
                + "<a href='" + portalUrl + "'>" + portalUrl + "</a>.</p>"
                + "<hr style='margin:24px 0;border:none;border-top:1px solid #e5e7eb;'/>"
                + "<p style='font-size:12px;color:#9ca3af;'>PropCheck | Quality Property Inspections</p>"
                + "</div></body></html>";
    }

    private String escapeHtml(String input) {
        if (input == null) return "";
        return input.replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                    .replace("\"", "&quot;");
    }
}
