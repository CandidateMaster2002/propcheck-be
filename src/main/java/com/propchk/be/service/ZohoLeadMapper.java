package com.propchk.be.service;

import com.propchk.be.entity.Booking;
import com.propchk.be.entity.Engineer;
import com.propchk.be.entity.Lead;
import com.propchk.be.entity.Role;
import com.propchk.be.entity.User;
import com.propchk.be.repository.BookingRepository;
import com.propchk.be.repository.EngineerRepository;
import com.propchk.be.repository.LeadRepository;
import com.propchk.be.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Shared Zoho → Lead mapping logic.
 *
 * Extracted from ZohoLeadSyncService so both the bulk-sync flow and the
 * webhook receiver can call it without duplicating code.
 */
@Component
public class ZohoLeadMapper {

    private static final Logger logger = LoggerFactory.getLogger(ZohoLeadMapper.class);

    private final LeadRepository leadRepository;
    private final UserRepository userRepository;
    private final BookingRepository bookingRepository;
    private final EngineerRepository engineerRepository;
    private final AdminPortalSyncService adminPortalSyncService;
    private final EmailService emailService;
    private final WatiService watiService;

    private volatile Map<String, Engineer> engineerByNameCache = null;
    private volatile long engineerCacheLoadedAt = 0;

    public ZohoLeadMapper(LeadRepository leadRepository,
                          UserRepository userRepository,
                          BookingRepository bookingRepository,
                          EngineerRepository engineerRepository,
                          AdminPortalSyncService adminPortalSyncService,
                          EmailService emailService,
                          WatiService watiService) {
        this.leadRepository = leadRepository;
        this.userRepository = userRepository;
        this.bookingRepository = bookingRepository;
        this.engineerRepository = engineerRepository;
        this.adminPortalSyncService = adminPortalSyncService;
        this.emailService = emailService;
        this.watiService = watiService;
    }

    private Map<String, Engineer> getEngineerByNameMap() {
        long now = System.currentTimeMillis();
        if (engineerByNameCache == null || (now - engineerCacheLoadedAt) > 300_000L) {
            Map<String, Engineer> map = new java.util.HashMap<>();
            for (Engineer eng : engineerRepository.findAll()) {
                if (eng.getName() != null) {
                    map.put(eng.getName().trim().toLowerCase(), eng);
                }
            }
            engineerByNameCache = map;
            engineerCacheLoadedAt = now;
        }
        return engineerByNameCache;
    }

    /**
     * Maps a single raw Zoho CRM record (as returned by the v6 API) onto a Lead entity
     * (upsert: existing record is updated, new record is created), then persists it.
     *
     * Also auto-creates a CUSTOMER user account for the lead's email address if one
     * doesn't already exist.
     *
     * @param record  the raw field map from the Zoho API response
     * @return the saved Lead entity
     */
    public Lead mapAndSave(Map<String, Object> record) {
        String zohoId = stringOrNull(record, "id");
        if (zohoId == null) {
            logger.warn("Record has no 'id' field — skipping. Record keys: {}", record.keySet());
            return null;
        }

        String rawPhone = stringOrNull(record, "Phone");
        String rawEmail = stringOrNull(record, "Email");

        Lead lead = leadRepository.findByZohoLeadId(zohoId)
                .or(() -> findExistingByPhoneOrEmail(rawPhone, rawEmail))
                .orElseGet(Lead::new);

        lead.setZohoLeadId(zohoId);
        lead.setCustomerName(stringOrNull(record, "Full_Name"));
        lead.setPhone(stringOrNull(record, "Phone"));
        lead.setEmail(stringOrNull(record, "Email"));
        lead.setCity(stringOrNull(record, "City1"));
        lead.setProjectName(stringOrNull(record, "Project_Name"));
        lead.setFlatNo(stringOrNull(record, "Unit_No"));
        lead.setBhkType(stringOrNull(record, "Unit_Type1"));

        lead.setInspectionType(stringOrNull(record, "param"));
        lead.setInspectionDateAndTime(stringOrNull(record, "Scheduled_date_and_time_of_inspection"));
        lead.setDealType(stringOrNull(record, "Property_Type"));
        lead.setBookedBy(extractNameFromMap(record.get("Created_By")));
        lead.setLeadOwner(extractNameFromMap(record.get("Owner")));
        lead.setInspectionDoneBy(firstNonBlank(record, "Inspected_By", "Inspection_Assigned_to"));
        lead.setRemarks(stringOrNull(record, "Remarks"));
        lead.setValidatorName(extractNameFromMap(record.get("Report_Validated_By")));
        lead.setDigitalTwinTagging(stringOrNull(record, "Digital_Twin"));
        lead.setReportStatus(stringOrNull(record, "Inspection_Report_Sent"));
        lead.setReportUrl(firstNonBlank(record, "Inspection_Report_URL", "Report_URL"));
        lead.setDealClosureDate(stringOrNull(record, "Deal_Closure_Date"));
        lead.setReportSentDate(stringOrNull(record, "Report_Sent_Date"));
        lead.setReInspectionDateAndTime(stringOrNull(record, "Re_Inspection_Date_Time"));
        lead.setReInspectionReportSent(stringOrNull(record, "Re_Inspection_Report_Sent"));
        lead.setReInspectionReportSentDate(stringOrNull(record, "Re_Inspection_Report_Sent_Date"));
        lead.setReInspectionReportUrl(stringOrNull(record, "Re_Inspection_Report_URL"));
        lead.setEmailApproval(stringOrNull(record, "Inspection_Email_Status"));
        lead.setZohoModifiedTime(stringOrNull(record, "Modified_Time"));

        // Payment fields (support both legacy and current Zoho CRM field API names)
        lead.setEstimateNo(firstNonBlank(record, "Estimate_No", "Invoice_No_1"));
        lead.setRetainerNo(firstNonBlank(record, "Retainer_No", "Retainer_No_1"));
        lead.setRetainerNo2(firstNonBlank(record, "Retainer_No_2", "Retainer_No2"));
        lead.setInspectionCost(doubleOrNull(record, "Inspection_Cost"));
        lead.setReInspectionCost(doubleOrNull(record, "Re_Inspection_Cost"));
        lead.setReceivedAmount(doubleOrNull(record, "Received_Amount"));
        lead.setPendingAmount(firstNonNullDouble(record, "Pending_Amount", "Pending_Amt"));
        lead.setTotalRevenue(doubleOrNull(record, "Revenue"));

        lead.setFullPaymentReceived(stringOrNull(record, "Full_Payment_Received"));
        lead.setRefund(stringOrNull(record, "Refund"));
        lead.setRefundAmount(doubleOrNull(record, "Refund_Amount"));
        lead.setRefundDate(stringOrNull(record, "Refund_Date"));
        lead.setRefundReason(stringOrNull(record, "Refund_Reason"));
        lead.setRefundInitiatedFor(stringOrNull(record, "Refund_Initiated_For"));

        lead.setPaymentStatus(computePaymentStatus(
                lead.getRefund(),
                lead.getFullPaymentReceived(),
                lead.getRefundAmount(),
                lead.getReceivedAmount(),
                lead.getPendingAmount(),
                lead.getTotalRevenue()
        ));

        lead.setSyncedAt(Instant.now());

        Lead saved = leadRepository.save(lead);

        // Auto-create a CUSTOMER portal account for this lead if one doesn't exist yet
        if (saved.getEmail() != null && !saved.getEmail().trim().isEmpty()) {
            String email = saved.getEmail().trim();
            if (userRepository.findByEmail(email).isEmpty()) {
                User user = new User();
                user.setName(saved.getCustomerName() != null ? saved.getCustomerName() : "Customer");
                user.setEmail(email);
                user.setPassword("123password"); // Default fixed password — customer must reset
                user.setRole(Role.CUSTOMER);
                user.setCity(saved.getCity());
                userRepository.save(user);
                logger.info("Auto-created CUSTOMER account for email: {}", email);
                try {
                    String propertyName = saved.getProjectName() != null ? saved.getProjectName() : "Your Property";
                    emailService.sendCustomerWelcomeEmail(email, user.getName(), propertyName, "123password");
                } catch (Exception e) {
                    logger.warn("Failed to send welcome email to {}: {}", email, e.getMessage());
                }
                try {
                    watiService.notifyWelcomeIfConfigured(saved);
                } catch (Exception e) {
                    logger.warn("Failed to send Wati welcome message: {}", e.getMessage());
                }
            }
        }

        // One-way sync Zoho booking state into our bookings table (only if no booking exists yet, so local test changes aren't overwritten)
        syncBookingFromZohoIfAbsent(saved, record);

        return saved;
    }

    private void syncBookingFromZohoIfAbsent(Lead lead, Map<String, Object> record) {
        if (lead == null || lead.getId() == null) return;
        if (!bookingRepository.findByLeadId(lead.getId()).isEmpty()) return;

        String zohoDateStr = lead.getInspectionDateAndTime();
        String reportSent = lead.getReportStatus();
        String validatorName = lead.getValidatorName();
        String inspectionConducted = stringOrNull(record, "Inspection_Conducted");
        String inspectorName = lead.getInspectionDoneBy();

        boolean isReportSent = isTruthy(reportSent);
        boolean isValidated = validatorName != null && !validatorName.trim().isEmpty();
        boolean isInspectionDone = isTruthy(inspectionConducted);
        boolean hasDate = zohoDateStr != null && !zohoDateStr.trim().isEmpty();
        boolean hasInspector = inspectorName != null && !inspectorName.trim().isEmpty();

        if (!isReportSent && !isValidated && !isInspectionDone && !hasDate && !hasInspector) {
            return;
        }

        LocalDate bookingDate = LocalDate.now();
        String slotTime = "10:00";
        String slot = "MORNING";

        if (hasDate) {
            try {
                String trimmed = zohoDateStr.trim();
                if (trimmed.contains("T") && (trimmed.contains("+") || trimmed.endsWith("Z"))) {
                    OffsetDateTime odt = OffsetDateTime.parse(trimmed);
                    bookingDate = odt.toLocalDate();
                    int hour = odt.getHour();
                    slotTime = String.format("%02d:%02d", hour, odt.getMinute());
                    slot = hour >= 13 ? "EVENING" : "MORNING";
                } else if (trimmed.length() >= 16 && (trimmed.contains(" ") || trimmed.contains("T"))) {
                    String normalized = trimmed.replace(" ", "T").substring(0, 16);
                    LocalDateTime ldt = LocalDateTime.parse(normalized);
                    bookingDate = ldt.toLocalDate();
                    int hour = ldt.getHour();
                    slotTime = String.format("%02d:%02d", hour, ldt.getMinute());
                    slot = hour >= 13 ? "EVENING" : "MORNING";
                } else if (trimmed.length() >= 10) {
                    bookingDate = LocalDate.parse(trimmed.substring(0, 10));
                }
            } catch (Exception e) {
                logger.debug("Could not parse Zoho inspectionDateAndTime '{}': {}", zohoDateStr, e.getMessage());
            }
        }

        String zohoSlot = stringOrNull(record, "Booking_Slot_Inspection");
        if (zohoSlot != null && zohoSlot.toLowerCase().contains("evening")) {
            slot = "EVENING";
            if ("10:00".equals(slotTime)) slotTime = "14:00";
        }

        Engineer matchedEngineer = null;
        String empNo = null;
        if (hasInspector) {
            matchedEngineer = getEngineerByNameMap().get(inspectorName.trim().toLowerCase());
            if (matchedEngineer != null) {
                empNo = matchedEngineer.getEmployeeNumber();
            }
        }

        String status;
        if (isReportSent) {
            status = "REPORT_SENT";
        } else if (isValidated) {
            status = "VALIDATION_DONE";
        } else if (isInspectionDone) {
            status = "INSPECTION_DONE";
        } else if (hasInspector) {
            status = "CONFIRMED";
        } else {
            status = "PENDING_ENGINEER_ASSIGNMENT";
        }

        Booking b = new Booking();
        b.setLeadId(lead.getId());
        b.setBookingType(lead.getInspectionType() != null && lead.getInspectionType().toLowerCase().contains("re")
                ? "REINSPECTION"
                : "INSPECTION");
        b.setCity(lead.getCity() != null && !lead.getCity().trim().isEmpty() ? lead.getCity().trim() : "Hyderabad");
        b.setDate(bookingDate);
        b.setSlot(slot);
        b.setSlotTime(slotTime);
        b.setEngineerEmployeeNumber(empNo);
        b.setStatus(status);
        if ("REINSPECTION".equals(b.getBookingType()) && lead.getReInspectionReportUrl() != null) {
            b.setReportUrl(lead.getReInspectionReportUrl());
        } else if (lead.getReportUrl() != null) {
            b.setReportUrl(lead.getReportUrl());
        }
        b.setCreatedByUserId(1L);
        b.setCreatedAt(Instant.now());
        b.setUpdatedAt(Instant.now());
        Booking savedBooking = bookingRepository.save(b);

        if ("PENDING_ENGINEER_ASSIGNMENT".equals(status) || "CONFIRMED".equals(status)) {
            adminPortalSyncService.notifyBookingCreated(lead, savedBooking);
            if (matchedEngineer != null) {
                adminPortalSyncService.notifyEngineerAssigned(lead, savedBooking, matchedEngineer);
            }
        }
    }

    private boolean isTruthy(String val) {
        if (val == null) return false;
        String t = val.trim();
        return t.equalsIgnoreCase("Yes") || t.equalsIgnoreCase("true");
    }

    private java.util.Optional<Lead> findExistingByPhoneOrEmail(String phone, String email) {
        if (email != null && !email.trim().isEmpty() && !email.toLowerCase().contains("example.com")) {
            java.util.Optional<Lead> byEmail = leadRepository.findFirstByEmailIgnoreCase(email.trim());
            if (byEmail.isPresent()) {
                logger.info("Deduplication: matched existing lead ID {} by email {}", byEmail.get().getId(), email);
                return byEmail;
            }
        }
        if (phone != null && !phone.trim().isEmpty()) {
            String digits = phone.replaceAll("[^0-9]", "");
            if (digits.length() >= 10) {
                String last10 = digits.substring(digits.length() - 10);
                List<Lead> byPhone = leadRepository.findByPhoneEndingWith(last10);
                if (!byPhone.isEmpty()) {
                    logger.info("Deduplication: matched existing lead ID {} by phone ending with {}", byPhone.get(0).getId(), last10);
                    return java.util.Optional.of(byPhone.get(0));
                }
            }
        }
        return java.util.Optional.empty();
    }

    // ─── helper utilities ────────────────────────────────────────────────────

    public String stringOrNull(Map<String, Object> record, String key) {
        Object val = record.get(key);
        return val != null ? val.toString() : null;
    }

    public Double doubleOrNull(Map<String, Object> record, String key) {
        Object val = record.get(key);
        if (val == null) return null;
        if (val instanceof Number) return ((Number) val).doubleValue();
        try { return Double.parseDouble(val.toString()); } catch (NumberFormatException e) { return null; }
    }

    public String firstNonBlank(Map<String, Object> record, String... keys) {
        for (String key : keys) {
            String val = stringOrNull(record, key);
            if (val != null && !val.trim().isEmpty()) {
                return val.trim();
            }
        }
        return null;
    }

    public Double firstNonNullDouble(Map<String, Object> record, String... keys) {
        for (String key : keys) {
            Double val = doubleOrNull(record, key);
            if (val != null) {
                return val;
            }
        }
        return null;
    }

    public String extractNameFromMap(Object obj) {
        if (obj instanceof Map) {
            Object name = ((Map<?, ?>) obj).get("name");
            return name != null ? name.toString() : null;
        }
        return obj != null ? obj.toString() : null;
    }

    public String computePaymentStatus(String refundFlag, String fullPaymentReceivedFlag,
                                       Double refund, Double received, Double pending) {
        return computePaymentStatus(refundFlag, fullPaymentReceivedFlag, refund, received, pending, null);
    }

    public String computePaymentStatus(String refundFlag, String fullPaymentReceivedFlag,
                                       Double refund, Double received, Double pending, Double totalRevenue) {
        
        if (refundFlag != null && (refundFlag.trim().equalsIgnoreCase("Yes") || refundFlag.trim().equalsIgnoreCase("true"))) {
            return "Refunded";
        }
        if (refund != null && refund > 0) {
            return "Refunded";
        }
        
        if (fullPaymentReceivedFlag != null && (fullPaymentReceivedFlag.trim().equalsIgnoreCase("Yes") || fullPaymentReceivedFlag.trim().equalsIgnoreCase("true"))) {
            return "Fully Paid";
        }
        
        if (pending != null && pending <= 100) return "Fully Paid";
        if (received != null && received > 0) return "Partially Paid";
        if (pending != null && pending > 100) {
            if (totalRevenue != null && pending < totalRevenue) {
                return "Partially Paid";
            }
            return "Payment Pending";
        }
        return "Data Not Updated";
    }
}
