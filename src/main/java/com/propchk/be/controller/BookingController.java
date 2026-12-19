package com.propchk.be.controller;

import com.propchk.be.dto.AssignEngineerRequest;
import com.propchk.be.dto.CreateBookingRequest;
import com.propchk.be.entity.Booking;
import com.propchk.be.entity.Engineer;
import com.propchk.be.entity.Lead;
import com.propchk.be.repository.BookingRepository;
import com.propchk.be.repository.EngineerRepository;
import com.propchk.be.service.BookingService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {

    private final BookingService bookingService;
    private final BookingRepository bookingRepository;
    private final EngineerRepository engineerRepository;
    private final com.propchk.be.service.TeamsNotificationService teamsNotificationService;
    private final com.propchk.be.repository.LeadRepository leadRepository;
    private final com.propchk.be.repository.UserRepository userRepository;
    private final com.propchk.be.service.AdminPortalSyncService adminPortalSyncService;

    public BookingController(BookingService bookingService,
                             BookingRepository bookingRepository,
                             EngineerRepository engineerRepository,
                             com.propchk.be.service.TeamsNotificationService teamsNotificationService,
                             com.propchk.be.repository.LeadRepository leadRepository,
                             com.propchk.be.repository.UserRepository userRepository,
                             com.propchk.be.service.AdminPortalSyncService adminPortalSyncService) {
        this.bookingService = bookingService;
        this.bookingRepository = bookingRepository;
        this.engineerRepository = engineerRepository;
        this.teamsNotificationService = teamsNotificationService;
        this.leadRepository = leadRepository;
        this.userRepository = userRepository;
        this.adminPortalSyncService = adminPortalSyncService;
    }

    /**
     * Check available capacity before creating a booking.
     * Returns: { availableSlots: N, canBook: true/false }
     */
    @GetMapping("/availability")
    public ResponseEntity<Map<String, Object>> checkAvailability(
            @RequestParam String city,
            @RequestParam String date,
            @RequestParam String slot,
            @RequestParam String bookingType) {
        int capacity = bookingService.getAvailableCapacity(
                city, LocalDate.parse(date), slot, bookingType);
        return ResponseEntity.ok(Map.of(
                "city", city,
                "date", date,
                "slot", slot,
                "availableSlots", capacity,
                "canBook", capacity > 0
        ));
    }

    /**
     * Bulk check availability for the frontend date picker UI.
     * Returns a summary of morning/evening availability for the next N days.
     */
    @GetMapping("/availability-calendar")
    public ResponseEntity<List<com.propchk.be.dto.DailyAvailability>> getAvailabilityCalendar(
            @RequestParam(required = false, defaultValue = "") String city,
            @RequestParam(required = false) String startDate,
            @RequestParam(defaultValue = "15") int days,
            @RequestParam(required = false, defaultValue = "INSPECTION") String bookingType) {
        
        LocalDate parsedDate;
        try {
            parsedDate = (startDate != null && !startDate.trim().isEmpty() && !startDate.equals("undefined")) 
                ? LocalDate.parse(startDate) : LocalDate.now();
        } catch (Exception e) {
            parsedDate = LocalDate.now();
        }

        return ResponseEntity.ok(bookingService.getAvailabilityCalendar(
                city, parsedDate, days, bookingType));
    }

    /** Create a new booking */
    @PostMapping
    public ResponseEntity<Booking> createBooking(@RequestBody CreateBookingRequest request) {
        Booking booking = bookingService.createBooking(request);
        return ResponseEntity.ok(booking);
    }

    /** Sales person approves a PENDING_APPROVAL booking */
    @PutMapping("/{id}/approve")
    public ResponseEntity<Booking> approveBooking(
            @PathVariable Long id,
            @RequestParam Long salesUserId) {
        return ResponseEntity.ok(bookingService.approveBooking(id, salesUserId));
    }

    /** City Head assigns an engineer to a booking */
    @PutMapping("/{id}/assign-engineer")
    public ResponseEntity<Booking> assignEngineer(
            @PathVariable Long id,
            @RequestBody AssignEngineerRequest request) {
        return ResponseEntity.ok(bookingService.assignEngineer(id, request));
    }

    @PutMapping("/for-lead/{leadId}/assign-engineer")
    public ResponseEntity<Booking> assignEngineerByLead(@PathVariable Long leadId, @RequestBody AssignEngineerRequest request) {
        Booking active = getActiveBookingForLead(leadId);
        return ResponseEntity.ok(bookingService.assignEngineer(active.getId(), request));
    }

    /** Cancel a booking with reason */
    @PutMapping("/{id}/cancel")
    public ResponseEntity<Booking> cancelBooking(
            @PathVariable Long id,
            @RequestParam(required = false, defaultValue = "Cancelled via portal") String reason,
            @RequestParam(required = false, defaultValue = "Operations / Portal") String cancelledBy) {
        return ResponseEntity.ok(bookingService.cancelBooking(id, reason, cancelledBy));
    }

    @PutMapping("/for-lead/{leadId}/cancel")
    public ResponseEntity<Booking> cancelBookingByLead(
            @PathVariable Long leadId,
            @RequestParam(required = false, defaultValue = "Cancelled via portal") String reason,
            @RequestParam(required = false, defaultValue = "Operations / Portal") String cancelledBy) {
        Booking active = getActiveBookingForLead(leadId);
        return ResponseEntity.ok(bookingService.cancelBooking(active.getId(), reason, cancelledBy));
    }

    /** Postpone a booking with remark */
    @PutMapping("/{id}/postpone")
    public ResponseEntity<Booking> postponeBooking(
            @PathVariable Long id,
            @RequestParam(required = false, defaultValue = "Postponed via portal") String remark,
            @RequestParam(required = false, defaultValue = "1") Long userId) {
        return ResponseEntity.ok(bookingService.postponeBooking(id, remark, userId));
    }

    @PutMapping("/for-lead/{leadId}/postpone")
    public ResponseEntity<Booking> postponeBookingByLead(
            @PathVariable Long leadId,
            @RequestParam(required = false, defaultValue = "Postponed via portal") String remark,
            @RequestParam(required = false, defaultValue = "1") Long userId) {
        Booking active = getActiveBookingForLead(leadId);
        return ResponseEntity.ok(bookingService.postponeBooking(active.getId(), remark, userId));
    }

    /** Mark inspection as completed */
    /** Mark inspection as completed */
    @PutMapping("/{id}/mark-done")
    public ResponseEntity<Booking> markInspectionDone(
            @PathVariable Long id,
            @RequestBody(required = false) java.util.Map<String, Object> payload) {
        String reportUrl = payload != null && payload.get("reportUrl") != null ? payload.get("reportUrl").toString() : null;
        Integer insScore = null;
        if (payload != null && payload.get("insScore") != null) {
            try { insScore = Integer.parseInt(payload.get("insScore").toString()); } catch (Exception ignored) {}
        }
        return ResponseEntity.ok(bookingService.markInspectionDone(id, reportUrl, insScore));
    }

    @PutMapping("/for-lead/{leadId}/mark-done")
    public ResponseEntity<Booking> markInspectionDoneByLead(
            @PathVariable Long leadId,
            @RequestBody(required = false) java.util.Map<String, Object> payload) {
        Booking active = getActiveBookingForLead(leadId);
        String reportUrl = payload != null && payload.get("reportUrl") != null ? payload.get("reportUrl").toString() : null;
        Integer insScore = null;
        if (payload != null && payload.get("insScore") != null) {
            try { insScore = Integer.parseInt(payload.get("insScore").toString()); } catch (Exception ignored) {}
        }
        return ResponseEntity.ok(bookingService.markInspectionDone(active.getId(), reportUrl, insScore));
    }

    /** Mark validation as completed — LOCKED on web; validation happens only in mobile app */
    @PutMapping("/{id}/mark-validation-done")
    public ResponseEntity<?> markValidationDone(
            @PathVariable Long id,
            @RequestBody(required = false) java.util.Map<String, Object> payload) {
        return ResponseEntity.status(403).body(Map.of(
                "error", "Validation can only be performed by the assigned Validator in the mobile app."
        ));
    }

    @PutMapping("/for-lead/{leadId}/mark-validation-done")
    public ResponseEntity<?> markValidationDoneByLead(
            @PathVariable Long leadId,
            @RequestBody(required = false) java.util.Map<String, Object> payload) {
        return ResponseEntity.status(403).body(Map.of(
                "error", "Validation can only be performed by the assigned Validator in the mobile app."
        ));
    }

    /** Get eligible validators (only City Leads + active Engineers, excluding the inspection's engineer) */
    @GetMapping("/validators")
    public ResponseEntity<List<Map<String, Object>>> getEligibleValidators(
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String excludeEmployeeNumber) {
        return ResponseEntity.ok(bookingService.getEligibleValidators(city, excludeEmployeeNumber));
    }

    /** City Lead allots a Validator for an inspection */
    @PostMapping("/{id}/assign-validator")
    public ResponseEntity<Booking> assignValidator(
            @PathVariable Long id,
            @RequestBody Map<String, Object> payload) {
        Long requestedByUserId = payload.get("requestedByUserId") != null ? Long.parseLong(payload.get("requestedByUserId").toString()) : null;
        String validatorEmployeeNumber = payload.get("validatorEmployeeNumber") != null ? payload.get("validatorEmployeeNumber").toString() : null;
        Long validatorUserId = payload.get("validatorUserId") != null ? Long.parseLong(payload.get("validatorUserId").toString()) : null;
        return ResponseEntity.ok(bookingService.assignValidator(id, requestedByUserId, validatorEmployeeNumber, validatorUserId));
    }

    @PostMapping("/for-lead/{leadId}/assign-validator")
    public ResponseEntity<Booking> assignValidatorByLead(
            @PathVariable Long leadId,
            @RequestBody Map<String, Object> payload) {
        Booking active = getActiveBookingForLead(leadId);
        Long requestedByUserId = payload.get("requestedByUserId") != null ? Long.parseLong(payload.get("requestedByUserId").toString()) : null;
        String validatorEmployeeNumber = payload.get("validatorEmployeeNumber") != null ? payload.get("validatorEmployeeNumber").toString() : null;
        Long validatorUserId = payload.get("validatorUserId") != null ? Long.parseLong(payload.get("validatorUserId").toString()) : null;
        return ResponseEntity.ok(bookingService.assignValidator(active.getId(), requestedByUserId, validatorEmployeeNumber, validatorUserId));
    }

    /** Webhook called by B2C / Mobile App when the assigned Validator marks an inspection validated */
    @PostMapping("/webhooks/validated")
    public ResponseEntity<Map<String, Object>> validationCompletedWebhook(@RequestBody Map<String, Object> payload) {
        Long leadId = payload.get("leadId") != null ? Long.parseLong(payload.get("leadId").toString()) : null;
        Long bookingId = payload.get("bookingId") != null ? Long.parseLong(payload.get("bookingId").toString()) : null;
        String remarks = payload.get("validatorRemarks") != null ? payload.get("validatorRemarks").toString() : null;

        Booking target;
        if (bookingId != null) {
            target = bookingService.markValidationDone(bookingId, remarks);
        } else if (leadId != null) {
            Booking active = getActiveBookingForLead(leadId);
            target = bookingService.markValidationDone(active.getId(), remarks);
        } else {
            return ResponseEntity.badRequest().body(Map.of("error", "leadId or bookingId is required"));
        }

        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "message", "Validation synced to PropCheck",
                "bookingId", target.getId(),
                "bookingStatus", target.getStatus()
        ));
    }

    /** Webhook for External Admin Portal to report inspection completion directly */
    @PostMapping("/webhooks/completed")
    public ResponseEntity<java.util.Map<String, Object>> inspectionCompletedWebhook(
            @RequestBody java.util.Map<String, Object> payload) {
        Long leadId = null;
        Long bookingId = null;
        if (payload.get("leadId") != null) {
            try { leadId = Long.parseLong(payload.get("leadId").toString()); } catch (Exception ignored) {}
        }
        if (payload.get("bookingId") != null) {
            try { bookingId = Long.parseLong(payload.get("bookingId").toString()); } catch (Exception ignored) {}
        }

        // Fallback matching by customer phone or email if leadId/bookingId not directly supplied
        if (bookingId == null && leadId == null) {
            String phone = payload.get("ownerPhone") != null ? payload.get("ownerPhone").toString() : (payload.get("phone") != null ? payload.get("phone").toString() : null);
            String email = payload.get("ownerEmail") != null ? payload.get("ownerEmail").toString() : (payload.get("email") != null ? payload.get("email").toString() : null);
            if (phone != null && !phone.trim().isEmpty()) {
                String cleanDigits = phone.replaceAll("[^0-9]", "");
                if (cleanDigits.length() >= 10) {
                    cleanDigits = cleanDigits.substring(cleanDigits.length() - 10);
                }
                var leads = leadRepository.findByPhoneEndingWith(cleanDigits);
                if (!leads.isEmpty()) {
                    leadId = leads.get(0).getId();
                }
            }
            if (leadId == null && email != null && !email.trim().isEmpty()) {
                leadRepository.findFirstByEmailIgnoreCase(email.trim()).ifPresent(l -> {
                    // assigned via lambda below
                });
                var leadOpt = leadRepository.findFirstByEmailIgnoreCase(email.trim());
                if (leadOpt.isPresent()) {
                    leadId = leadOpt.get().getId();
                }
            }
        }

        String reportUrl = payload.get("reportUrl") != null ? payload.get("reportUrl").toString() : null;
        Integer insScore = null;
        if (payload.get("insScore") != null) {
            try { insScore = Integer.parseInt(payload.get("insScore").toString()); } catch (Exception ignored) {}
        }

        Booking booking;
        if (bookingId != null) {
            booking = bookingService.markInspectionDone(bookingId, reportUrl, insScore);
        } else if (leadId != null) {
            Booking active = getActiveBookingForLead(leadId);
            booking = bookingService.markInspectionDone(active.getId(), reportUrl, insScore);
        } else {
            return ResponseEntity.badRequest().body(java.util.Map.of("error", "Could not resolve booking: leadId, bookingId, phone, or email must be provided in webhook payload"));
        }

        return ResponseEntity.ok(java.util.Map.of(
            "status", "SUCCESS",
            "message", "Inspection successfully marked as done in PropCheck",
            "bookingId", booking.getId(),
            "bookingStatus", booking.getStatus()
        ));
    }

    /** LOCKED on web: Validation happens only in mobile app */
    @PostMapping("/{id}/approve")
    public ResponseEntity<?> approveReport(@PathVariable Long id) {
        return ResponseEntity.status(403).body(Map.of(
                "error", "Validation can only be performed by the assigned Validator in the mobile app."
        ));
    }

    private boolean isReportUnlocked(Booking b) {
        if (b == null) return false;
        String s = b.getStatus();
        return "VALIDATION_DONE".equals(s) || "REPORT_SENT".equals(s) || "APPROVED".equals(s);
    }

    /** Fetch full B2C Property inspection report (snags, photos, scores, spaces) by booking ID */
    @GetMapping("/{id}/b2c-report")
    public ResponseEntity<Map<String, Object>> getB2cReportByBooking(@PathVariable Long id) {
        Booking booking = bookingRepository.findById(id).orElse(null);
        Lead lead = null;
        Long leadId = null;
        Long bookingId = null;
        if (booking != null) {
            if (!isReportUnlocked(booking)) {
                return ResponseEntity.status(403).body(Map.of(
                        "status", false,
                        "message", "Inspection report is locked until validated by the assigned Validator in the mobile app."
                ));
            }
            bookingId = booking.getId();
            leadId = booking.getLeadId();
            if (leadId != null) {
                lead = leadRepository.findById(leadId).orElse(null);
            }
        } else {
            lead = leadRepository.findById(id).orElse(null);
            if (lead != null) {
                leadId = lead.getId();
                List<Booking> bookings = bookingRepository.findByLeadId(leadId);
                Booking latest = bookings.isEmpty() ? null : bookings.get(bookings.size() - 1);
                if (!isReportUnlocked(latest)) {
                    return ResponseEntity.status(403).body(Map.of(
                            "status", false,
                            "message", "Inspection report is locked until validated by the assigned Validator in the mobile app."
                    ));
                }
            }
        }
        String phone = lead != null ? lead.getPhone() : null;
        String email = lead != null ? lead.getEmail() : null;
        return ResponseEntity.ok(adminPortalSyncService.fetchB2cPropertyReport(leadId, bookingId, phone, email));
    }

    /** Fetch full B2C Property inspection report by lead ID */
    @GetMapping("/for-lead/{leadId}/b2c-report")
    public ResponseEntity<Map<String, Object>> getB2cReportByLead(@PathVariable Long leadId) {
        Lead lead = leadRepository.findById(leadId).orElse(null);
        List<Booking> bookings = bookingRepository.findByLeadId(leadId);
        Booking latest = bookings.isEmpty() ? null : bookings.get(bookings.size() - 1);
        if (!isReportUnlocked(latest)) {
            return ResponseEntity.status(403).body(Map.of(
                    "status", false,
                    "message", "Inspection report is locked until validated by the assigned Validator in the mobile app."
            ));
        }
        Long bookingId = latest.getId();
        String phone = lead != null ? lead.getPhone() : null;
        String email = lead != null ? lead.getEmail() : null;
        return ResponseEntity.ok(adminPortalSyncService.fetchB2cPropertyReport(leadId, bookingId, phone, email));
    }

    /** Fetch official PropChk-branded HTML report (for PDF/Print) by booking ID or lead ID */
    @GetMapping("/{id}/official-report")
    public ResponseEntity<Map<String, Object>> getOfficialReportByBooking(@PathVariable Long id) {
        Booking booking = bookingRepository.findById(id).orElse(null);
        Lead lead = null;
        Long leadId = null;
        Long bookingId = null;
        if (booking != null) {
            if (!isReportUnlocked(booking)) {
                return ResponseEntity.status(403).body(Map.of(
                        "status", false,
                        "message", "Inspection report is locked until validated by the assigned Validator in the mobile app."
                ));
            }
            bookingId = booking.getId();
            leadId = booking.getLeadId();
            if (leadId != null) lead = leadRepository.findById(leadId).orElse(null);
        } else {
            lead = leadRepository.findById(id).orElse(null);
            if (lead != null) {
                leadId = lead.getId();
                List<Booking> bookings = bookingRepository.findByLeadId(leadId);
                Booking latest = bookings.isEmpty() ? null : bookings.get(bookings.size() - 1);
                if (!isReportUnlocked(latest)) {
                    return ResponseEntity.status(403).body(Map.of(
                            "status", false,
                            "message", "Inspection report is locked until validated by the assigned Validator in the mobile app."
                    ));
                }
                bookingId = latest != null ? latest.getId() : null;
            }
        }
        String phone = lead != null ? lead.getPhone() : null;
        String email = lead != null ? lead.getEmail() : null;
        Map<String, Object> propResp = adminPortalSyncService.fetchB2cPropertyReport(leadId, bookingId, phone, email);
        Object dataObj = propResp.get("data");
        if (!(dataObj instanceof Map<?, ?> dataMap) || dataMap.get("_id") == null) {
            return ResponseEntity.status(404).body(Map.of("status", false, "message", "B2C property not found for this booking."));
        }
        return ResponseEntity.ok(adminPortalSyncService.fetchOfficialReportHtml(dataMap.get("_id").toString()));
    }

    /** Fast batch backfill of bookings from already-synced Zoho leads (skips leads that already have a booking) */
    @PostMapping("/backfill-from-leads")
    public ResponseEntity<Map<String, Object>> backfillBookingsFromLeads(
            @RequestParam(required = false, defaultValue = "false") boolean resetBookings,
            @RequestParam(required = false, defaultValue = "0") int limit) {
        if (resetBookings) {
            bookingRepository.deleteAllInBatch();
        }

        List<Lead> allLeads = leadRepository.findAll();
        allLeads.sort((a, b) -> {
            String ma = a.getZohoModifiedTime() != null ? a.getZohoModifiedTime() : "";
            String mb = b.getZohoModifiedTime() != null ? b.getZohoModifiedTime() : "";
            int cmp = mb.compareTo(ma);
            if (cmp != 0) return cmp;
            Long ida = a.getId() != null ? a.getId() : 0L;
            Long idb = b.getId() != null ? b.getId() : 0L;
            return idb.compareTo(ida);
        });
        if (limit > 0 && allLeads.size() > limit) {
            allLeads = allLeads.subList(0, limit);
        }
        java.util.Set<Long> existingLeadIds = bookingRepository.findAll().stream()
                .map(Booking::getLeadId)
                .collect(java.util.stream.Collectors.toSet());

        Map<String, Engineer> engineerByName = new java.util.HashMap<>();
        engineerRepository.findAll().forEach(eng -> {
            if (eng.getName() != null) {
                engineerByName.put(eng.getName().trim().toLowerCase(), eng);
            }
        });

        List<Booking> toSave = new java.util.ArrayList<>();
        java.util.Map<Long, Lead> leadById = new java.util.HashMap<>();
        java.util.Map<Long, Engineer> engByLeadId = new java.util.HashMap<>();

        for (Lead lead : allLeads) {
            if (lead.getId() == null || existingLeadIds.contains(lead.getId())) continue;

            String zohoDateStr = lead.getInspectionDateAndTime();
            String reportSent = lead.getReportStatus();
            String validatorName = lead.getValidatorName();
            String inspectorName = lead.getInspectionDoneBy();

            boolean isReportSent = reportSent != null && (reportSent.trim().equalsIgnoreCase("Yes") || reportSent.trim().equalsIgnoreCase("true"));
            boolean isValidated = validatorName != null && !validatorName.trim().isEmpty();
            boolean hasDate = zohoDateStr != null && !zohoDateStr.trim().isEmpty();
            boolean hasInspector = inspectorName != null && !inspectorName.trim().isEmpty();

            if (!isReportSent && !isValidated && !hasDate && !hasInspector) {
                continue;
            }

            LocalDate bookingDate = LocalDate.now();
            String slotTime = "10:00";
            String slot = "MORNING";

            if (hasDate) {
                try {
                    String trimmed = zohoDateStr.trim();
                    if (trimmed.contains("T") && (trimmed.contains("+") || trimmed.endsWith("Z"))) {
                        java.time.OffsetDateTime odt = java.time.OffsetDateTime.parse(trimmed);
                        bookingDate = odt.toLocalDate();
                        int hour = odt.getHour();
                        slotTime = String.format("%02d:%02d", hour, odt.getMinute());
                        slot = hour >= 13 ? "EVENING" : "MORNING";
                    } else if (trimmed.length() >= 16 && (trimmed.contains(" ") || trimmed.contains("T"))) {
                        java.time.LocalDateTime ldt = java.time.LocalDateTime.parse(trimmed.replace(" ", "T").substring(0, 16));
                        bookingDate = ldt.toLocalDate();
                        int hour = ldt.getHour();
                        slotTime = String.format("%02d:%02d", hour, ldt.getMinute());
                        slot = hour >= 13 ? "EVENING" : "MORNING";
                    } else if (trimmed.length() >= 10) {
                        bookingDate = LocalDate.parse(trimmed.substring(0, 10));
                    }
                } catch (Exception ignored) {}
            }

            Engineer matchedEng = hasInspector ? engineerByName.get(inspectorName.trim().toLowerCase()) : null;
            String empNo = matchedEng != null ? matchedEng.getEmployeeNumber() : null;

            String status;
            if (isReportSent) {
                status = "REPORT_SENT";
            } else if (isValidated) {
                status = "VALIDATION_DONE";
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
            b.setCreatedByUserId(1L);
            b.setCreatedAt(java.time.Instant.now());
            b.setUpdatedAt(java.time.Instant.now());
            toSave.add(b);
            leadById.put(lead.getId(), lead);
            if (matchedEng != null) engByLeadId.put(lead.getId(), matchedEng);
        }

        List<Booking> saved = bookingRepository.saveAll(toSave);
        for (Booking b : saved) {
            if ("PENDING_ENGINEER_ASSIGNMENT".equals(b.getStatus()) || "CONFIRMED".equals(b.getStatus())) {
                Lead l = leadById.get(b.getLeadId());
                adminPortalSyncService.notifyBookingCreated(l, b);
                Engineer eng = engByLeadId.get(b.getLeadId());
                if (eng != null) {
                    adminPortalSyncService.notifyEngineerAssigned(l, b, eng);
                }
            }
        }

        return ResponseEntity.ok(Map.of(
                "totalLeadsChecked", allLeads.size(),
                "bookingsCreated", saved.size()
        ));
    }

    /** VALIDATOR: Reject a completed inspection report with remarks */
    @PostMapping("/{id}/reject")
    public ResponseEntity<Booking> rejectReport(
            @PathVariable Long id,
            @RequestParam(required = false, defaultValue = "Rejected by validator") String remarks) {
        return ResponseEntity.ok(bookingService.rejectReport(id, remarks));
    }

    /** Mark report as sent */
    @PutMapping(value = {"/{id}/report-sent", "/{id}/send-report"})
    public ResponseEntity<Booking> markReportSent(@PathVariable Long id) {
        return ResponseEntity.ok(bookingService.markReportSent(id));
    }

    @PutMapping(value = {"/for-lead/{leadId}/report-sent", "/for-lead/{leadId}/send-report"})
    public ResponseEntity<Booking> markReportSentByLead(@PathVariable Long leadId) {
        Booking active = getActiveBookingForLead(leadId);
        return ResponseEntity.ok(bookingService.markReportSent(active.getId()));
    }

    private Booking getActiveBookingForLead(Long leadId) {
        List<Booking> activeBookings = bookingRepository.findActiveBookingsByLeadIds(java.util.List.of(leadId));
        if (activeBookings.isEmpty()) {
            throw new RuntimeException("No active booking found for lead: " + leadId);
        }
        return activeBookings.get(0);
    }

    /** Reschedule a booking — same rules as creation apply (capacity, payment, city) */
    @PutMapping("/{id}/reschedule")
    public ResponseEntity<Booking> rescheduleBooking(
            @PathVariable Long id,
            @RequestBody com.propchk.be.dto.RescheduleBookingRequest request) {
        return ResponseEntity.ok(bookingService.rescheduleBooking(id, request));
    }

    @PutMapping("/for-lead/{leadId}/reschedule")
    public ResponseEntity<Booking> rescheduleBookingByLead(
            @PathVariable Long leadId,
            @RequestBody com.propchk.be.dto.RescheduleBookingRequest request) {
        Booking active = getActiveBookingForLead(leadId);
        return ResponseEntity.ok(bookingService.rescheduleBooking(active.getId(), request));
    }

    /** Get a single booking */
    @GetMapping("/{id}")
    public ResponseEntity<Booking> getBooking(@PathVariable Long id) {
        return bookingRepository.findById(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    /** List all bookings (optionally filter by city or status) */
    @GetMapping
    public ResponseEntity<List<Booking>> listBookings(
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String status) {
        List<Booking> bookings;
        if (city != null && status != null) {
            bookings = bookingRepository.findByCityAndStatus(city, status);
        } else if (city != null) {
            bookings = bookingRepository.findByCity(city);
        } else if (status != null) {
            bookings = bookingRepository.findByStatus(status);
        } else {
            bookings = bookingRepository.findAll();
        }
        return ResponseEntity.ok(bookings);
    }

    /** All CONFLICT bookings for a city (City Head dashboard) */
    @GetMapping("/conflicts")
    public ResponseEntity<List<Booking>> getConflicts(
            @RequestParam(required = false) String city) {
        List<Booking> conflicts = city != null
                ? bookingRepository.findByCityAndStatusOrderByDateAsc(city, "CONFLICT")
                : bookingRepository.findByStatus("CONFLICT");
        return ResponseEntity.ok(conflicts);
    }

    /** Customer's own bookings */
    @GetMapping("/my")
    public ResponseEntity<List<Booking>> getMyBookings(@RequestParam Long userId) {
        java.util.LinkedHashMap<Long, Booking> byId = new java.util.LinkedHashMap<>();
        bookingRepository.findByCreatedByUserIdOrderByDateDesc(userId)
                .forEach(b -> byId.put(b.getId(), b));

        userRepository.findById(userId).ifPresent(user -> {
            if (user.getEmail() != null && !user.getEmail().trim().isEmpty()) {
                leadRepository.findByEmail(user.getEmail().trim()).ifPresent(lead -> {
                    bookingRepository.findByLeadId(lead.getId())
                            .forEach(b -> byId.putIfAbsent(b.getId(), b));
                });
            }
        });

        List<Booking> result = new java.util.ArrayList<>(byId.values());
        result.sort((a, b) -> {
            if (a.getDate() == null && b.getDate() == null) return 0;
            if (a.getDate() == null) return 1;
            if (b.getDate() == null) return -1;
            return b.getDate().compareTo(a.getDate());
        });

        java.util.Map<String, String> engNames = new java.util.HashMap<>();
        for (Booking b : result) {
            String empNo = b.getEngineerEmployeeNumber();
            if (empNo != null && !empNo.isEmpty()) {
                String engName = engNames.computeIfAbsent(empNo,
                        k -> engineerRepository.findByEmployeeNumber(k).map(Engineer::getName).orElse(null));
                b.setEngineerName(engName);
            }
        }
        return ResponseEntity.ok(result);
    }

    /** Safely parse dates, or return bad request */
    @GetMapping("/available-engineers")
    public ResponseEntity<List<Engineer>> getAvailableEngineers(
            @RequestParam String city,
            @RequestParam String date,
            @RequestParam String slot) {
        LocalDate bookingDate;
        try {
            // safely handle strings like "2026-09-28 10:00" if FE sends it directly
            bookingDate = LocalDate.parse(date.split(" ")[0]); 
        } catch (Exception e) {
            return ResponseEntity.badRequest().build();
        }
        
        // Get all active engineers in city; fall back to all active engineers for outstation/unmapped cities (e.g. "Others")
        List<Engineer> all = engineerRepository.findActiveByCity(city);
        if (all.isEmpty()) {
            all = engineerRepository.findAllActive();
        }
        // Filter out those on leave or already booked in this slot
        List<Engineer> available = all.stream()
                .filter(e -> {
                    boolean onLeave = !bookingService.getEngineerLeaveRepository()
                            .findApprovedLeavesOnDate(e.getEmployeeNumber(), bookingDate).isEmpty();
                    if (onLeave) return false;
                    // Check if already booked in this slot
                    long alreadyBooked = bookingRepository.findAll().stream()
                            .filter(b -> e.getEmployeeNumber().equals(b.getEngineerEmployeeNumber())
                                    && bookingDate.equals(b.getDate())
                                    && slot.equals(b.getSlot())
                                    && !"CANCELLED".equals(b.getStatus()))
                            .count();
                    return alreadyBooked == 0;
                })
                .toList();
        return ResponseEntity.ok(available);
    }

    private String resolveBookingCity(Booking booking) {
        if (booking == null) return null;
        if (booking.getLeadId() != null) {
            Lead lead = leadRepository.findById(booking.getLeadId()).orElse(null);
            if (lead != null && lead.getCity() != null && !lead.getCity().isBlank()
                    && !"Others".equalsIgnoreCase(lead.getCity())
                    && !"Other".equalsIgnoreCase(lead.getCity())) {
                if (booking.getCity() == null || !lead.getCity().equalsIgnoreCase(booking.getCity())) {
                    booking.setCity(lead.getCity());
                    bookingRepository.save(booking);
                }
            }
        }
        return booking.getCity();
    }

    /** Easier endpoint for FE: just pass the booking ID! */
    @GetMapping("/{bookingId}/available-engineers")
    public ResponseEntity<List<Engineer>> getAvailableEngineersByBooking(@PathVariable Long bookingId) {
        return bookingRepository.findById(bookingId).map(booking ->
            getAvailableEngineers(resolveBookingCity(booking), booking.getDate().toString(), booking.getSlot())
        ).orElse(ResponseEntity.notFound().build());
    }

    /** EVEN EASIER endpoint for FE: just pass the LEAD ID (since the button is on the Lead row) */
    @GetMapping("/for-lead/{leadId}/available-engineers")
    public ResponseEntity<List<Engineer>> getAvailableEngineersByLead(@PathVariable Long leadId) {
        // Find the active booking for this lead
        List<Booking> activeBookings = bookingRepository.findActiveBookingsByLeadIds(java.util.List.of(leadId));
        if (activeBookings.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Booking booking = activeBookings.get(0);
        return getAvailableEngineers(resolveBookingCity(booking), booking.getDate().toString(), booking.getSlot());
    }

    /**
     * Demo endpoint: Triggers an urgent conflict alert card to Microsoft Teams for a booking.
     * POST /api/bookings/test-conflict-teams?bookingId=1
     */
    @PostMapping("/test-conflict-teams")
    public ResponseEntity<Map<String, Object>> testConflictAlert(@RequestParam(required = false) Long bookingId) {
        Booking booking;
        if (bookingId != null) {
            booking = bookingRepository.findById(bookingId).orElse(null);
        } else {
            booking = bookingRepository.findAll().stream().findFirst().orElse(null);
        }

        if (booking == null) {
            // Create a mock booking for demo if database has none
            booking = new Booking();
            booking.setLeadId(6315L);
            booking.setCity("Bangalore");
            booking.setDate(LocalDate.now().plusDays(1));
            booking.setSlot("MORNING");
            booking.setSlotTime("10:30");
            booking.setEngineerEmployeeNumber("EMP-104");
        }

        final Booking targetBooking = booking;
        final Long leadId = targetBooking.getLeadId();

        Lead lead = leadRepository.findById(leadId).orElseGet(() -> {
            Lead dummy = new Lead();
            dummy.setId(leadId);
            dummy.setCustomerName("Hari Krishna");
            dummy.setProjectName("Prestige Falcon City");
            dummy.setCity("Bangalore");
            return dummy;
        });

        String engName = "Rahul Sharma";
        String leaveType = "Sick / Medical Leave";
        String reason = "Engineer EMP-104 has emergency approved leave on " + booking.getDate() + " (" + leaveType + ")";

        teamsNotificationService.sendConflictAlertNotification(booking, lead, engName, leaveType, reason);
        return ResponseEntity.ok(Map.of(
                "status", "ok",
                "message", "Conflict alert sent to Microsoft Teams!",
                "customer", lead.getCustomerName(),
                "engineer", engName
        ));
    }
}
