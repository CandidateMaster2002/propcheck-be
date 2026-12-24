package com.propchk.be.service;

import com.propchk.be.dto.AssignEngineerRequest;
import com.propchk.be.dto.CreateBookingRequest;
import com.propchk.be.dto.RescheduleBookingRequest;
import com.propchk.be.entity.Booking;
import com.propchk.be.entity.Engineer;
import com.propchk.be.entity.Lead;
import com.propchk.be.entity.User;
import com.propchk.be.exception.InvalidCredentialsException;
import com.propchk.be.repository.BookingRepository;
import com.propchk.be.repository.EngineerLeaveRepository;
import com.propchk.be.repository.EngineerRepository;
import com.propchk.be.repository.LeadRepository;
import com.propchk.be.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

@Service
public class BookingService {

    private static final Logger logger = LoggerFactory.getLogger(BookingService.class);

    private static final Set<String> MORNING_SLOTS = Set.of("09:30", "10:00", "10:30");
    private static final Set<String> EVENING_SLOTS = Set.of("13:30", "14:00", "14:30");

    /**
     * Cities where PropCheck has resident engineers.
     * Any city outside this set requires manual sales approval regardless of payment or role.
     */
    private static final Set<String> STANDARD_CITIES = Set.of(
            "Bangalore", "Hyderabad", "Delhi NCR", "Pune", "Mumbai"
    );

    /**
     * Inspection plan types that allow the customer to also book a Re-inspection.
     * Sourced from the Zoho CRM `param` / inspectionType field on the Lead.
     */
    private static final Set<String> PLANS_WITH_REINSPECTION = Set.of(
            "Inspection+Re-Inspection",
            "Inspection+Re-Inspection+Interior"
    );

    private final BookingRepository bookingRepository;
    private final EngineerRepository engineerRepository;
    private final EngineerLeaveRepository leaveRepository;
    private final LeadRepository leadRepository;
    private final UserRepository userRepository;
    private final TeamsNotificationService teamsNotificationService;
    private final EmailService emailService;
    private final AdminPortalSyncService adminPortalSyncService;
    private final WatiService watiService;
    private final ZohoWriteBackService zohoWriteBackService;

    public BookingService(BookingRepository bookingRepository,
                          EngineerRepository engineerRepository,
                          EngineerLeaveRepository leaveRepository,
                          LeadRepository leadRepository,
                          UserRepository userRepository,
                          TeamsNotificationService teamsNotificationService,
                          EmailService emailService,
                          AdminPortalSyncService adminPortalSyncService,
                          WatiService watiService,
                          ZohoWriteBackService zohoWriteBackService) {
        this.bookingRepository = bookingRepository;
        this.engineerRepository = engineerRepository;
        this.leaveRepository = leaveRepository;
        this.leadRepository = leadRepository;
        this.userRepository = userRepository;
        this.teamsNotificationService = teamsNotificationService;
        this.emailService = emailService;
        this.adminPortalSyncService = adminPortalSyncService;
        this.watiService = watiService;
        this.zohoWriteBackService = zohoWriteBackService;
    }

    /**
     * Returns how many free engineer slots are available for a given city + date + slot.
     * Formula: engineers without approved leave - existing active bookings for same slot.
     */
    public int getAvailableCapacity(String city, LocalDate date, String slot, String bookingType) {
        // 1. All active QC engineers in the city
        List<Engineer> engineers = engineerRepository.findActiveByCity(city);

        // 2. Remove engineers on approved leave that day
        long available = engineers.stream()
                .filter(e -> leaveRepository.findApprovedLeavesOnDate(e.getEmployeeNumber(), date).isEmpty())
                .count();

        // 3. Subtract already-booked slots
        long alreadyBooked = bookingRepository.countActiveBookings(city, date, slot);

        int capacity = (int) (available - alreadyBooked);
        logger.info("Availability check — city={} date={} slot={} | engineers={} available={} booked={} capacity={}",
                city, date, slot, engineers.size(), available, alreadyBooked, Math.max(capacity, 0));
        return Math.max(capacity, 0);
    }
    
    /**
     * Bulk checks availability for a range of dates.
     * Used by the frontend date-picker UI to disable unavailable buttons upfront.
     * Rewritten to fetch all data in 3 queries instead of N*N queries for extreme speed.
     */
    public List<com.propchk.be.dto.DailyAvailability> getAvailabilityCalendar(
            String city, LocalDate startDate, int days, String bookingType) {
        
        List<com.propchk.be.dto.DailyAvailability> result = new java.util.ArrayList<>();
        boolean isStandardCity = STANDARD_CITIES.contains(city);
        LocalDate endDate = startDate.plusDays(days - 1);

        if (!isStandardCity) {
            // Non-standard cities are manually reviewed, so they appear "available" to book
            for (int i = 0; i < days; i++) {
                LocalDate date = startDate.plusDays(i);
                com.propchk.be.dto.DailyAvailability day = new com.propchk.be.dto.DailyAvailability();
                day.setDate(date.toString());
                day.setMorningAvailable(true);
                day.setEveningAvailable(true);
                day.setAnyAvailable(true);
                result.add(day);
            }
            return result;
        }

        // --- OPTIMIZED BULK FETCH ---
        List<Engineer> engineers = engineerRepository.findActiveByCity(city);
        List<String> empNums = engineers.stream().map(Engineer::getEmployeeNumber).collect(java.util.stream.Collectors.toList());
        
        List<com.propchk.be.entity.EngineerLeave> leaves = empNums.isEmpty() ? java.util.Collections.emptyList() : 
            getEngineerLeaveRepository().findApprovedLeavesInRange(empNums, startDate, endDate);
        
        List<Booking> bookings = bookingRepository.findActiveBookingsByCityAndDateRange(city, startDate, endDate);

        // Pre-compute leaves per date (Note: multiple engineers can be on leave the same day)
        java.util.Map<LocalDate, java.util.Set<String>> engineersOnLeavePerDate = new java.util.HashMap<>();
        for (com.propchk.be.entity.EngineerLeave leave : leaves) {
            LocalDate cur = leave.getFromDate();
            LocalDate endL = leave.getToDate();
            while (!cur.isAfter(endL)) {
                if (!cur.isBefore(startDate) && !cur.isAfter(endDate)) {
                    engineersOnLeavePerDate.computeIfAbsent(cur, k -> new java.util.HashSet<>()).add(leave.getEmployeeNumber());
                }
                cur = cur.plusDays(1);
            }
        }

        // Pre-compute bookings per date -> slot -> count
        java.util.Map<LocalDate, java.util.Map<String, Long>> bookingsPerDateSlot = new java.util.HashMap<>();
        for (Booking b : bookings) {
            bookingsPerDateSlot.computeIfAbsent(b.getDate(), k -> new java.util.HashMap<>())
                .merge(b.getSlot(), 1L, Long::sum);
        }

        for (int i = 0; i < days; i++) {
            LocalDate date = startDate.plusDays(i);
            com.propchk.be.dto.DailyAvailability day = new com.propchk.be.dto.DailyAvailability();
            day.setDate(date.toString());

            int onLeave = engineersOnLeavePerDate.getOrDefault(date, java.util.Collections.emptySet()).size();
            int baseAvailable = Math.max(0, engineers.size() - onLeave);

            long morningBooked = bookingsPerDateSlot.getOrDefault(date, java.util.Collections.emptyMap()).getOrDefault("MORNING", 0L);
            long eveningBooked = bookingsPerDateSlot.getOrDefault(date, java.util.Collections.emptyMap()).getOrDefault("EVENING", 0L);

            int morningCapacity = (int) (baseAvailable - morningBooked);
            int eveningCapacity = (int) (baseAvailable - eveningBooked);

            day.setMorningAvailable(morningCapacity > 0);
            day.setEveningAvailable(eveningCapacity > 0);
            day.setAnyAvailable(morningCapacity > 0 || eveningCapacity > 0);
            
            result.add(day);
        }
        return result;
    }


    /**
     * Creates a booking after validating:
     * 1. Lead exists
     * 2. Booking type eligibility (re-inspection rules)
     * 3. Capacity availability
     * 4. Slot time validity
     * Sets status based on payment status and who is booking.
     */
    public Booking createBooking(CreateBookingRequest req) {
        Lead lead = leadRepository.findById(req.getLeadId())
                .orElseThrow(() -> new RuntimeException("Lead not found: " + req.getLeadId()));

        User creator = userRepository.findById(req.getCreatedByUserId())
                .orElseThrow(() -> new RuntimeException("User not found: " + req.getCreatedByUserId()));

        String role = creator.getRole() != null ? creator.getRole().name() : "CUSTOMER";
        String paymentStatus = lead.getPaymentStatus();

        // PAYMENT STATUS GUARDS
        // 1. Refunded leads cannot be booked by anyone
        if ("Refunded".equalsIgnoreCase(paymentStatus)) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Booking not allowed: this lead has been refunded. Please contact the sales team.");
        }

        // 2. Partial paid guard: Only City Lead / Admin has permission to schedule inspections for partially paid leads
        if (!"Fully Paid".equalsIgnoreCase(paymentStatus)) {
            if ("CUSTOMER".equalsIgnoreCase(role) || "SALES".equalsIgnoreCase(role)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, 
                    "Only City Lead has permission to schedule inspections for partially paid leads."
                );
            }
        }

        // DUPLICATE ACTIVE BOOKING GUARD (applies to ALL roles)
        if ("INSPECTION".equals(req.getBookingType())) {
            boolean alreadyHasActive = bookingRepository.existsActiveBookingForLeadAndType(lead.getId(), "INSPECTION");
            if (alreadyHasActive) {
                throw new RuntimeException(
                    "This lead already has an active inspection booking. " +
                    "Please cancel or reschedule the existing booking first.");
            }
        }

        // Validate slot time
        validateSlotTime(req.getSlot(), req.getSlotTime());

        LocalDate bookingDate = LocalDate.parse(req.getDate());
        if (bookingDate.isBefore(LocalDate.now())) {
            throw new RuntimeException("Cannot book a date in the past.");
        }

        // Validate booking type eligibility
        validateBookingType(lead, req.getBookingType());

        boolean isStandardCity = STANDARD_CITIES.contains(req.getCity());

        // Capacity check — only for standard cities; other cities are manually approved by sales
        if (isStandardCity) {
            int capacity = getAvailableCapacity(req.getCity(), bookingDate, req.getSlot(), req.getBookingType());
            if (capacity <= 0) {
                throw new RuntimeException(
                    "No engineers available in " + req.getCity() + " on " + req.getDate()
                    + " for the " + req.getSlot() + " slot. Please choose a different date or time.");
            }
        }

        // Determine initial status
        String status;

        if (!"CUSTOMER".equals(role)) {
            // Sales/City Head/Admin — always goes to pending assignment regardless of payment
            // (Refunded was already blocked above)
            status = "PENDING_ENGINEER_ASSIGNMENT";
        } else {
            // Customer self-serve bookings
            if (!isStandardCity) {
                // Non-standard city: always needs sales approval
                status = "PENDING_APPROVAL";
                logger.info("Booking for non-standard city '{}' by customer — routing to PENDING_APPROVAL.", req.getCity());
            } else {
                // Standard city customer: payment determines routing
                if ("Fully Paid".equals(paymentStatus)) {
                    status = "PENDING_ENGINEER_ASSIGNMENT"; // Auto-approved
                } else {
                    // Partially Paid → needs approval (Unpaid already blocked above)
                    status = "PENDING_APPROVAL";
                }
            }
        }

        Booking booking = new Booking();
        booking.setLeadId(req.getLeadId());
        booking.setBookingType(req.getBookingType());
        booking.setCity(req.getCity());
        booking.setDate(bookingDate);
        booking.setSlot(req.getSlot());
        booking.setSlotTime(req.getSlotTime());
        booking.setStatus(status);
        booking.setCreatedByUserId(req.getCreatedByUserId());
        booking.setCreatedAt(Instant.now());
        booking.setUpdatedAt(Instant.now());

        Booking saved = bookingRepository.save(booking);

        // Update Lead fields to reflect the new booking
        lead.setInspectionDateAndTime(req.getDate() + " " + req.getSlotTime());
        lead.setBookedBy(creator.getName());
        leadRepository.save(lead);

        // Two-Way Sync: Notify external B2C Admin Portal
        adminPortalSyncService.notifyBookingCreated(lead, saved);
        zohoWriteBackService.pushLeadUpdateAsync(lead);

        // Email notification to customer
        try {
            if (lead.getEmail() != null && !lead.getEmail().trim().isEmpty()) {
                String prop = buildPropertyLabel(lead, saved.getCity());
                String dateStr = saved.getDate().toString();
                String timeStr = saved.getSlotTime() != null ? saved.getSlotTime() : saved.getSlot();
                if ("PENDING_APPROVAL".equals(status)) {
                    emailService.sendBookingPendingEmail(lead.getEmail(), lead.getCustomerName(), prop, dateStr, timeStr);
                } else {
                    emailService.sendBookingConfirmationEmail(lead.getEmail(), lead.getCustomerName(), prop, dateStr, timeStr);
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to send booking creation email: {}", e.getMessage());
        }
        try {
            watiService.notifyBookingCreated(lead, saved);
        } catch (Exception e) {
            logger.warn("Failed to send Wati booking creation message: {}", e.getMessage());
        }

        logger.info("Booking created — ID {} | Lead {} | {} | {} {} | {} | Status: {}",
                saved.getId(), lead.getCustomerName(), req.getCity(),
                req.getDate(), req.getSlot(), req.getBookingType(), status);
        return saved;
    }

    /**
     * Sales person approves a PENDING_APPROVAL booking (for partial-pay customers).
     */
    public Booking approveBooking(Long bookingId, Long salesUserId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found: " + bookingId));

        if (!"PENDING_APPROVAL".equals(booking.getStatus())) {
            throw new RuntimeException("Booking is not in PENDING_APPROVAL status.");
        }

        booking.setStatus("PENDING_ENGINEER_ASSIGNMENT");
        booking.setApprovedByUserId(salesUserId);
        booking.setUpdatedAt(Instant.now());
        Booking saved = bookingRepository.save(booking);
        leadRepository.findById(saved.getLeadId()).ifPresent(lead -> {
            try {
                if (lead.getEmail() != null && !lead.getEmail().trim().isEmpty()) {
                    String prop = buildPropertyLabel(lead, saved.getCity());
                    String timeStr = saved.getSlotTime() != null ? saved.getSlotTime() : saved.getSlot();
                    emailService.sendBookingConfirmationEmail(lead.getEmail(), lead.getCustomerName(), prop, saved.getDate().toString(), timeStr);
                }
            } catch (Exception e) {
                logger.warn("Failed to send booking approval email: {}", e.getMessage());
            }
            try {
                watiService.notifyBookingApproved(lead, saved);
            } catch (Exception e) {
                logger.warn("Failed to send Wati booking approval message: {}", e.getMessage());
            }
        });
        logger.info("Booking {} approved by User {}", bookingId, salesUserId);
        return saved;
    }

    /**
     * City Head assigns a specific engineer to a PENDING_ENGINEER_ASSIGNMENT or CONFLICT booking.
     */
    public Booking assignEngineer(Long bookingId, AssignEngineerRequest req) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found: " + bookingId));

        if (!"PENDING_ENGINEER_ASSIGNMENT".equals(booking.getStatus())
                && !"CONFLICT".equals(booking.getStatus())) {
            throw new RuntimeException("Booking must be in PENDING_ENGINEER_ASSIGNMENT or CONFLICT status.");
        }

        // Verify engineer is not on leave on that date
        List<?> leaves = leaveRepository.findApprovedLeavesOnDate(
                req.getEngineerEmployeeNumber(), booking.getDate());
        if (!leaves.isEmpty()) {
            throw new RuntimeException("Engineer " + req.getEngineerEmployeeNumber()
                    + " has approved leave on " + booking.getDate() + ". Please select a different engineer.");
        }

        // Verify engineer is not already booked for this slot
        long existingForEngineer = bookingRepository.findAll().stream()
                .filter(b -> req.getEngineerEmployeeNumber().equals(b.getEngineerEmployeeNumber())
                        && b.getDate().equals(booking.getDate())
                        && b.getSlot().equals(booking.getSlot())
                        && !"CANCELLED".equals(b.getStatus())
                        && !b.getId().equals(bookingId))
                .count();
        if (existingForEngineer > 0) {
            throw new RuntimeException("Engineer " + req.getEngineerEmployeeNumber()
                    + " already has a booking in the " + booking.getSlot() + " slot on " + booking.getDate());
        }

        booking.setEngineerEmployeeNumber(req.getEngineerEmployeeNumber());
        booking.setStatus("CONFIRMED");
        booking.setConflictReason(null);
        booking.setConflictDetectedAt(null);
        booking.setUpdatedAt(Instant.now());
        Booking saved = bookingRepository.save(booking);

        // Two-Way Sync: Notify external B2C Admin Portal & update Lead's assigned engineer name
        leadRepository.findById(saved.getLeadId()).ifPresent(lead -> {
            engineerRepository.findByEmployeeNumber(req.getEngineerEmployeeNumber()).ifPresent(eng -> {
                lead.setInspectionDoneBy(eng.getName());
                leadRepository.save(lead);
                adminPortalSyncService.notifyEngineerAssigned(lead, saved, eng);
                zohoWriteBackService.pushLeadUpdateAsync(lead);
                String prop = buildPropertyLabel(lead, saved.getCity());
                String dateStr = saved.getDate().toString();
                String timeStr = saved.getSlotTime() != null ? saved.getSlotTime() : saved.getSlot();
                try {
                    emailService.sendEngineerAssignedEmail(eng.getEmail(), eng.getName(), lead.getCustomerName(), prop, dateStr, timeStr, lead.getPhone());
                } catch (Exception e) {
                    logger.warn("Failed to send engineer assignment email to {}: {}", eng.getEmail(), e.getMessage());
                }
                try {
                    if (lead.getEmail() != null && !lead.getEmail().trim().isEmpty()) {
                        emailService.sendBookingStatusEmail(
                                lead.getEmail(),
                                "Engineer Assigned – PropCheck Inspection on " + dateStr,
                                "Engineer Assigned",
                                "Engineer Allotted",
                                "#dbeafe",
                                "#1e40af",
                                "Dear <strong>" + (lead.getCustomerName() != null ? lead.getCustomerName() : "Homeowner") + "</strong>,<br/><br/>An inspection engineer (<strong>" + eng.getName() + "</strong>) has been assigned to your property inspection.",
                                prop,
                                dateStr,
                                timeStr,
                                false
                        );
                    }
                } catch (Exception e) {
                    logger.warn("Failed to send customer engineer-assigned email: {}", e.getMessage());
                }
                try {
                    watiService.notifyEngineerAssigned(lead, saved, eng);
                } catch (Exception e) {
                    logger.warn("Failed to send Wati engineer-assigned message: {}", e.getMessage());
                }
            });
        });

        logger.info("Booking {} confirmed — Engineer {} assigned by City Head {}",
                bookingId, req.getEngineerEmployeeNumber(), req.getCityHeadUserId());
        return saved;
    }

    /**
     * Cancel a booking with mandatory/optional reason.
     */
    public Booking cancelBooking(Long bookingId) {
        return cancelBooking(bookingId, "No reason provided", "Operations / Portal");
    }

    public Booking cancelBooking(Long bookingId, String reason, String cancelledBy) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found: " + bookingId));
        booking.setStatus("CANCELLED");
        booking.setCancelReason(reason != null && !reason.trim().isEmpty() ? reason : "Cancelled via portal");
        booking.setEngineerEmployeeNumber(null); // free up engineer
        booking.setUpdatedAt(Instant.now());
        Booking saved = bookingRepository.save(booking);

        leadRepository.findById(saved.getLeadId()).ifPresent(lead -> {
            lead.setInspectionDateAndTime("CANCELLED");
            leadRepository.save(lead);
            adminPortalSyncService.notifyBookingCancelled(lead, saved, reason);
            zohoWriteBackService.pushLeadUpdateAsync(lead);
            try {
                teamsNotificationService.sendCancellationAlertNotification(saved, lead, cancelledBy != null ? cancelledBy : "Operations / Portal");
            } catch (Exception e) {
                logger.error("Failed to send Teams cancellation notification: {}", e.getMessage());
            }
            try {
                if (lead.getEmail() != null && !lead.getEmail().trim().isEmpty()) {
                    String prop = buildPropertyLabel(lead, saved.getCity());
                    String timeStr = saved.getSlotTime() != null ? saved.getSlotTime() : saved.getSlot();
                    emailService.sendBookingStatusEmail(
                            lead.getEmail(),
                            "Booking Cancelled – PropCheck Inspection",
                            "Booking Cancelled",
                            "Cancelled",
                            "#fee2e2",
                            "#991b1b",
                            "Dear <strong>" + (lead.getCustomerName() != null ? lead.getCustomerName() : "Homeowner") + "</strong>,<br/><br/>Your property inspection booking has been cancelled."
                                    + (saved.getCancelReason() != null ? " Reason: <em>" + saved.getCancelReason() + "</em>." : ""),
                            prop,
                            saved.getDate().toString(),
                            timeStr,
                            false
                    );
                }
            } catch (Exception e) {
                logger.warn("Failed to send cancellation email: {}", e.getMessage());
            }
            try {
                watiService.notifyBookingCancelled(lead, saved);
            } catch (Exception e) {
                logger.warn("Failed to send Wati cancellation message: {}", e.getMessage());
            }
        });
        return saved;
    }

    /**
     * Postpone a booking with a remark. Frees up the engineer while keeping lead active for rescheduling.
     */
    public Booking postponeBooking(Long bookingId, String remark, Long userId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found: " + bookingId));
        
        booking.setStatus("POSTPONED");
        booking.setPostponeReason(remark != null && !remark.trim().isEmpty() ? remark : "Postponed by user");
        booking.setEngineerEmployeeNumber(null); // free up engineer
        booking.setUpdatedAt(Instant.now());
        Booking saved = bookingRepository.save(booking);

        leadRepository.findById(saved.getLeadId()).ifPresent(lead -> {
            lead.setInspectionDateAndTime("POSTPONED");
            leadRepository.save(lead);
            adminPortalSyncService.notifyBookingPostponed(lead, saved, remark);
            zohoWriteBackService.pushLeadUpdateAsync(lead);
            try {
                if (lead.getEmail() != null && !lead.getEmail().trim().isEmpty()) {
                    String prop = buildPropertyLabel(lead, saved.getCity());
                    String timeStr = saved.getSlotTime() != null ? saved.getSlotTime() : saved.getSlot();
                    emailService.sendBookingStatusEmail(
                            lead.getEmail(),
                            "Inspection Put On Hold – PropCheck",
                            "Inspection On Hold",
                            "Postponed",
                            "#fef3c7",
                            "#92400e",
                            "Dear <strong>" + (lead.getCustomerName() != null ? lead.getCustomerName() : "Homeowner") + "</strong>,<br/><br/>Your inspection has been put on hold."
                                    + (saved.getPostponeReason() != null ? " Note: <em>" + saved.getPostponeReason() + "</em>." : "")
                                    + " You can reschedule anytime from your portal.",
                            prop,
                            saved.getDate().toString(),
                            timeStr,
                            false
                    );
                }
            } catch (Exception e) {
                logger.warn("Failed to send postpone email: {}", e.getMessage());
            }
            try {
                watiService.notifyBookingPostponed(lead, saved);
            } catch (Exception e) {
                logger.warn("Failed to send Wati postpone message: {}", e.getMessage());
            }
        });

        logger.info("Booking {} postponed with remark: '{}' by User {}", bookingId, remark, userId);
        return saved;
    }

    /**
     * Mark an inspection as completed.
     */
    public Booking markInspectionDone(Long bookingId) {
        return markInspectionDone(bookingId, null, null);
    }

    public Booking markInspectionDone(Long bookingId, String reportUrl, Integer insScore) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found: " + bookingId));
        String currentStatus = booking.getStatus();
        boolean alreadyValidatedOrSent = "VALIDATION_DONE".equals(currentStatus)
                || "APPROVED".equals(currentStatus)
                || "REPORT_SENT".equals(currentStatus);
        if (!alreadyValidatedOrSent) {
            booking.setStatus("INSPECTION_DONE");
        }
        if (reportUrl != null && !reportUrl.trim().isEmpty()) {
            booking.setReportUrl(reportUrl.trim());
        }
        if (insScore != null) {
            booking.setInsScore(insScore);
        }
        booking.setUpdatedAt(Instant.now());
        Booking saved = bookingRepository.save(booking);

        if (!alreadyValidatedOrSent) {
            leadRepository.findById(booking.getLeadId()).ifPresent(lead -> {
                lead.setReportStatus("Inspection Done");
                leadRepository.save(lead);
                zohoWriteBackService.pushLeadUpdateAsync(lead);
                try {
                    if (lead.getEmail() != null && !lead.getEmail().trim().isEmpty()) {
                        String prop = buildPropertyLabel(lead, saved.getCity());
                        String timeStr = saved.getSlotTime() != null ? saved.getSlotTime() : saved.getSlot();
                        emailService.sendBookingStatusEmail(
                                lead.getEmail(),
                                "Inspection Completed – PropCheck Quality Review in Progress",
                                "Inspection Completed",
                                "Inspection Done",
                                "#e0e7ff",
                                "#3730a3",
                                "Dear <strong>" + (lead.getCustomerName() != null ? lead.getCustomerName() : "Homeowner") + "</strong>,<br/><br/>Our engineer has completed the on-site inspection of your property. Our quality validation team is now reviewing the findings and will share your final report shortly.",
                                prop,
                                saved.getDate().toString(),
                                timeStr,
                                false
                        );
                    }
                } catch (Exception e) {
                    logger.warn("Failed to send inspection-done email: {}", e.getMessage());
                }
                try {
                    watiService.notifyInspectionDone(lead, saved);
                } catch (Exception e) {
                    logger.warn("Failed to send Wati inspection-done message: {}", e.getMessage());
                }
            });
        }
        return saved;
    }

    /**
     * Mark the report as validated but held back (e.g., waiting for payment).
     */
    public Booking markValidationDone(Long bookingId) {
        return markValidationDone(bookingId, null);
    }

    public Booking markValidationDone(Long bookingId, String remarks) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found: " + bookingId));
        
        if (!"INSPECTION_DONE".equals(booking.getStatus())
                && !"VALIDATOR_ALLOTTED".equals(booking.getStatus())
                && !"COMPLETED".equals(booking.getStatus())) {
            throw new RuntimeException("Booking must be in INSPECTION_DONE or VALIDATOR_ALLOTTED status before validating.");
        }

        booking.setStatus("VALIDATION_DONE");
        if (remarks != null && !remarks.trim().isEmpty()) {
            booking.setValidatorRemarks(remarks.trim());
        }
        booking.setValidatedAt(Instant.now());
        booking.setUpdatedAt(Instant.now());
        Booking saved = bookingRepository.save(booking);

        leadRepository.findById(booking.getLeadId()).ifPresent(lead -> {
            lead.setReportStatus("Validation Done");
            if (remarks != null && !remarks.trim().isEmpty()) {
                lead.setValidatorRemarks(remarks.trim());
            }
            leadRepository.save(lead);

            // Two-Way Sync: notify external Admin Portal that report has been validated
            adminPortalSyncService.notifyValidationDone(lead, saved, remarks);
        });
        return saved;
    }

    /**
     * VALIDATOR action — Approve a completed inspection report.
     * Transitions status: COMPLETED → APPROVED
     */
    public Booking approveReport(Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found: " + bookingId));
        if (!"COMPLETED".equals(booking.getStatus()) && !"INSPECTION_DONE".equals(booking.getStatus())) {
            throw new RuntimeException("Only COMPLETED or INSPECTION_DONE bookings can be approved. Current: " + booking.getStatus());
        }
        booking.setStatus("APPROVED");
        booking.setUpdatedAt(Instant.now());
        Booking saved = bookingRepository.save(booking);
        leadRepository.findById(booking.getLeadId()).ifPresent(lead -> {
            lead.setReportStatus("Report Approved");
            leadRepository.save(lead);
            adminPortalSyncService.notifyValidationDone(lead, saved, "Report Approved by Validator");
        });
        logger.info("Booking {} approved by validator.", bookingId);
        return saved;
    }

    /**
     * VALIDATOR action — Reject a completed inspection report with remarks.
     * Transitions status: COMPLETED → REJECTED (inspector must redo/update report)
     */
    public Booking rejectReport(Long bookingId, String remarks) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found: " + bookingId));
        if (!"COMPLETED".equals(booking.getStatus()) && !"INSPECTION_DONE".equals(booking.getStatus())) {
            throw new RuntimeException("Only COMPLETED or INSPECTION_DONE bookings can be rejected. Current: " + booking.getStatus());
        }
        booking.setStatus("REJECTED");
        booking.setCancelReason(remarks != null && !remarks.trim().isEmpty() ? remarks : "Rejected by validator");
        booking.setUpdatedAt(Instant.now());
        Booking saved = bookingRepository.save(booking);
        leadRepository.findById(booking.getLeadId()).ifPresent(lead -> {
            lead.setReportStatus("Report Rejected");
            leadRepository.save(lead);
        });
        logger.info("Booking {} rejected by validator with remarks: '{}'", bookingId, remarks);
        return saved;
    }

    /**
     * Mark the final report as sent to the customer.
     */
    public Booking markReportSent(Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found: " + bookingId));
        
        if (!"VALIDATION_DONE".equals(booking.getStatus()) && !"APPROVED".equals(booking.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Booking must be validated in the mobile app before sending the report.");
        }

        Lead lead = leadRepository.findById(booking.getLeadId()).orElse(null);
        if (lead != null && !"Fully Paid".equalsIgnoreCase(lead.getPaymentStatus())) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Report cannot be sent: Customer payment status is '" + (lead.getPaymentStatus() != null ? lead.getPaymentStatus() : "Pending")
                + "'. The final report is only dispatched to the customer once full payment has been received."
            );
        }

        booking.setStatus("REPORT_SENT");
        booking.setUpdatedAt(Instant.now());
        Booking saved = bookingRepository.save(booking);

        if (lead != null) {
            if ("REINSPECTION".equalsIgnoreCase(booking.getBookingType())) {
                lead.setReInspectionReportSent("Yes");
                lead.setReInspectionReportSentDate(LocalDate.now().toString());
            } else {
                lead.setReportStatus("Report Sent");
                lead.setReportSentDate(LocalDate.now().toString());
            }
            leadRepository.save(lead);

            // Automatically dispatch inspection report email to customer
            String customerEmail = lead.getEmail();
            String customerName = lead.getCustomerName();
            String property = lead.getProjectName() != null ? (lead.getProjectName() + (lead.getFlatNo() != null ? " - " + lead.getFlatNo() : "")) : booking.getCity();
            String reportUrl = booking.getReportUrl() != null ? booking.getReportUrl() : lead.getReportUrl();
            Integer score = booking.getInsScore();

            if (customerEmail != null && !customerEmail.trim().isEmpty()) {
                emailService.sendInspectionReportEmail(customerEmail, customerName, property, reportUrl, score, saved.getId());
            }

            // Two-Way Sync: notify external Admin Portal that report has been dispatched
            adminPortalSyncService.notifyReportSent(lead, saved, reportUrl);
            zohoWriteBackService.pushLeadUpdateAsync(lead);
            try {
                watiService.notifyReportSent(lead, saved);
            } catch (Exception e) {
                logger.warn("Failed to send Wati report-sent message: {}", e.getMessage());
            }
        }
        return saved;
    }

    /**
     * Reschedule a booking to a new date/slot/time.
     * Applies the same rules as booking creation:
     * - New date must be in the future
     * - Same slot time validation
     * - Capacity check on new slot (standard cities only)
     * - Non-standard cities always go back to PENDING_APPROVAL
     * - Customer with partial payment goes back to PENDING_APPROVAL
     * - Engineer assignment is cleared (city head must re-assign)
     * - CONFLICT and PENDING bookings can be rescheduled; CANCELLED cannot
     */
    public Booking rescheduleBooking(Long bookingId, RescheduleBookingRequest req) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found: " + bookingId));

        if ("CANCELLED".equals(booking.getStatus())) {
            throw new RuntimeException("Cannot reschedule a cancelled booking.");
        }

        LocalDate oldDate = booking.getDate();
        LocalDate newDate = LocalDate.parse(req.getDate());
        if (newDate.isBefore(LocalDate.now())) {
            throw new RuntimeException("Cannot reschedule to a date in the past.");
        }

        // Validate slot time
        validateSlotTime(req.getSlot(), req.getSlotTime());

        boolean isStandardCity = STANDARD_CITIES.contains(booking.getCity());

        // Capacity check on new slot (standard cities only)
        if (isStandardCity) {
            int capacity = getAvailableCapacity(booking.getCity(), newDate, req.getSlot(), booking.getBookingType());
            if (capacity <= 0) {
                throw new RuntimeException(
                    "No engineers available in " + booking.getCity() + " on " + req.getDate()
                    + " for the " + req.getSlot() + " slot. Please choose a different date or time.");
            }
        }

        // Determine new status — same logic as booking creation
        User requester = userRepository.findById(req.getRequestedByUserId())
                .orElseThrow(() -> new RuntimeException("User not found: " + req.getRequestedByUserId()));
        String role = requester.getRole().name();

        String newStatus;

        if (!"CUSTOMER".equals(role)) {
            // Sales, City Head, Admin → straight to pending assignment
            newStatus = "PENDING_ENGINEER_ASSIGNMENT";
        } else {
            // Customer self-serve reschedule
            if (!isStandardCity) {
                newStatus = "PENDING_APPROVAL";
            } else {
                Lead lead = leadRepository.findById(booking.getLeadId())
                        .orElseThrow(() -> new RuntimeException("Lead not found: " + booking.getLeadId()));
                String paymentStatus = lead.getPaymentStatus();
                if ("Fully Paid".equals(paymentStatus)) {
                    newStatus = "PENDING_ENGINEER_ASSIGNMENT";
                } else if ("Partially Paid".equals(paymentStatus)) {
                    newStatus = "PENDING_APPROVAL";
                } else {
                    throw new RuntimeException("Rescheduling not allowed: payment status is " + paymentStatus);
                }
            }
        }

        // Clear engineer assignment — city head must re-assign for the new date
        String previousEngineer = booking.getEngineerEmployeeNumber();
        booking.setDate(newDate);
        booking.setSlot(req.getSlot());
        booking.setSlotTime(req.getSlotTime());
        booking.setStatus(newStatus);
        booking.setEngineerEmployeeNumber(null);  // reset
        booking.setConflictReason(null);
        booking.setConflictDetectedAt(null);
        booking.setUpdatedAt(Instant.now());

        Booking saved = bookingRepository.save(booking);

        // Update Lead fields to reflect the rescheduled booking date
        Lead leadToUpdate = leadRepository.findById(booking.getLeadId())
                .orElseThrow(() -> new RuntimeException("Lead not found: " + booking.getLeadId()));
        leadToUpdate.setInspectionDateAndTime(req.getDate() + " " + req.getSlotTime());
        leadRepository.save(leadToUpdate);

        // Two-Way Sync: Notify B2C Admin Portal of rescheduled date/time
        adminPortalSyncService.notifyBookingCreated(leadToUpdate, saved);
        zohoWriteBackService.pushLeadUpdateAsync(leadToUpdate);

        try {
            teamsNotificationService.sendRescheduleAlertNotification(saved, leadToUpdate, oldDate, newDate, role);
        } catch (Exception e) {
            logger.error("Failed to send Teams reschedule alert: {}", e.getMessage());
        }

        try {
            if (leadToUpdate.getEmail() != null && !leadToUpdate.getEmail().trim().isEmpty()) {
                String prop = buildPropertyLabel(leadToUpdate, saved.getCity());
                String timeStr = saved.getSlotTime() != null ? saved.getSlotTime() : saved.getSlot();
                emailService.sendBookingStatusEmail(
                        leadToUpdate.getEmail(),
                        "Booking Rescheduled – PropCheck Inspection on " + newDate,
                        "Booking Rescheduled",
                        "Rescheduled",
                        "#dbeafe",
                        "#1e40af",
                        "Dear <strong>" + (leadToUpdate.getCustomerName() != null ? leadToUpdate.getCustomerName() : "Homeowner") + "</strong>,<br/><br/>Your property inspection has been rescheduled from <strong>" + oldDate + "</strong> to <strong>" + newDate + "</strong>.",
                        prop,
                        newDate.toString(),
                        timeStr,
                        true
                );
            }
        } catch (Exception e) {
            logger.warn("Failed to send reschedule email: {}", e.getMessage());
        }
        try {
            watiService.notifyBookingRescheduled(leadToUpdate, saved, oldDate != null ? oldDate.toString() : null);
        } catch (Exception e) {
            logger.warn("Failed to send Wati reschedule message: {}", e.getMessage());
        }

        logger.info("Booking {} rescheduled to {} {} {} by User {} | Previous engineer: {} cleared | New status: {}",
                bookingId, newDate, req.getSlot(), req.getSlotTime(),
                req.getRequestedByUserId(), previousEngineer, newStatus);
        return saved;
    }



    public void validateSlotTime(String slot, String slotTime) {
        if ("MORNING".equalsIgnoreCase(slot) && !MORNING_SLOTS.contains(slotTime)) {
            throw new IllegalArgumentException("Invalid morning slot time: " + slotTime + ". Allowed: 09:30, 10:00, 10:30");
        }
        if ("EVENING".equalsIgnoreCase(slot) && !EVENING_SLOTS.contains(slotTime)) {
            throw new IllegalArgumentException("Invalid evening slot time: " + slotTime + ". Allowed: 13:30, 14:00, 14:30");
        }
    }

    public EngineerLeaveRepository getEngineerLeaveRepository() {
        return leaveRepository;
    }

    private void validateBookingType(Lead lead, String bookingType) {
        if ("REINSPECTION".equals(bookingType)) {
            // Must have re-inspection plan — check the inspectionType field from Zoho CRM
            // Eligible plans: "Inspection+Re-Inspection" or "Inspection+Re-Inspection+Interior"
            String plan = lead.getInspectionType();
            boolean hasReInspectionPlan = plan != null && PLANS_WITH_REINSPECTION.contains(plan.trim());
            if (!hasReInspectionPlan) {
                throw new RuntimeException(
                    "This customer has not purchased a re-inspection plan. " +
                    "Their plan is: '" + (plan != null ? plan : "not set") + "'." +
                    " Only 'Inspection+Re-Inspection' or 'Inspection+Re-Inspection+Interior' plans allow re-inspection booking.");
            }
            // Prior inspection report must be delivered (reportStatus = "Yes" or portal booking completed/sent)
            boolean inspectionDone = "Yes".equalsIgnoreCase(lead.getReportStatus())
                    || bookingRepository.findByLeadId(lead.getId()).stream().anyMatch(b ->
                        "INSPECTION_DONE".equals(b.getStatus())
                        || "VALIDATION_DONE".equals(b.getStatus())
                        || "REPORT_SENT".equals(b.getStatus())
                        || "COMPLETED".equals(b.getStatus()));
            if (!inspectionDone) {
                throw new RuntimeException(
                    "Re-inspection can only be booked after the inspection report has been delivered. " +
                    "Current report status: '" + lead.getReportStatus() + "'.");
            }
            // Must have a prior INSPECTION booking in our system
            boolean priorInspectionExists = bookingRepository
                    .existsActiveBookingForLeadAndType(lead.getId(), "INSPECTION");
            if (!priorInspectionExists) {
                throw new RuntimeException("No prior inspection booking found for this customer.");
            }
        } else if ("INSPECTION".equals(bookingType)) {
            // Must not already have an active inspection booking
            boolean alreadyHasInspection = bookingRepository
                    .existsActiveBookingForLeadAndType(lead.getId(), "INSPECTION");
            if (alreadyHasInspection) {
                throw new RuntimeException("This customer already has an active inspection booking.");
            }
        } else {
            throw new RuntimeException("Invalid booking type: " + bookingType + ". Must be INSPECTION or REINSPECTION.");
        }
    }

    /**
     * Returns eligible validators: ONLY Users with Role.CITY_HEAD and active Keka Engineers.
     * Excludes the engineer who performed the inspection (excludeEmployeeNumber).
     */
    public List<java.util.Map<String, Object>> getEligibleValidators(String city, String excludeEmployeeNumber) {
        List<java.util.Map<String, Object>> result = new java.util.ArrayList<>();

        // 1. City Heads
        for (User u : userRepository.findByRole(com.propchk.be.entity.Role.CITY_HEAD)) {
            if (city != null && !city.isBlank() && u.getCity() != null
                    && !u.getCity().isBlank() && !u.getCity().equalsIgnoreCase(city.trim())) {
                continue;
            }
            java.util.Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("validatorType", "CITY_HEAD");
            item.put("userId", u.getId());
            item.put("employeeNumber", null);
            item.put("name", u.getName());
            item.put("email", u.getEmail());
            item.put("city", u.getCity() != null ? u.getCity() : "");
            item.put("label", u.getName() + " (City Lead" + (u.getCity() != null && !u.getCity().isBlank() ? " - " + u.getCity() : "") + ")");
            result.add(item);
        }

        // 2. Active Engineers (excluding the one who did the inspection)
        List<Engineer> engineers = (city != null && !city.isBlank())
                ? engineerRepository.findActiveByCity(city.trim())
                : engineerRepository.findAllActive();
        for (Engineer e : engineers) {
            if (excludeEmployeeNumber != null && !excludeEmployeeNumber.isBlank()
                    && excludeEmployeeNumber.equalsIgnoreCase(e.getEmployeeNumber())) {
                continue;
            }
            java.util.Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("validatorType", "ENGINEER");
            item.put("userId", null);
            item.put("employeeNumber", e.getEmployeeNumber());
            item.put("name", e.getName());
            item.put("email", e.getEmail());
            item.put("city", e.getMappedCity() != null ? e.getMappedCity() : "");
            item.put("label", e.getName() + " (Engineer" + (e.getMappedCity() != null && !e.getMappedCity().isBlank() ? " - " + e.getMappedCity() : "") + ")");
            result.add(item);
        }

        return result;
    }

    /**
     * City Lead allots a Validator (must be CITY_HEAD or active Engineer, never the inspection's engineer).
     */
    public Booking assignValidator(Long bookingId, Long requestedByUserId, String validatorEmployeeNumber, Long validatorUserId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId));

        if (requestedByUserId != null) {
            User actor = userRepository.findById(requestedByUserId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "User not found"));
            if (actor.getRole() != com.propchk.be.entity.Role.CITY_HEAD && actor.getRole() != com.propchk.be.entity.Role.SUPER_ADMIN) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only City Lead can allot a Validator.");
            }
        }

        String vName;
        String vEmail;
        String vNumber = null;
        String vCity = booking.getCity();

        if (validatorUserId != null) {
            User cityHead = userRepository.findById(validatorUserId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Validator user not found"));
            if (cityHead.getRole() != com.propchk.be.entity.Role.CITY_HEAD) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only City Lead or Engineer can become Validator.");
            }
            // Guard: if this user's email matches the inspection's engineer email, block
            if (booking.getEngineerEmployeeNumber() != null && cityHead.getEmail() != null) {
                engineerRepository.findByEmployeeNumber(booking.getEngineerEmployeeNumber()).ifPresent(eng -> {
                    if (eng.getEmail() != null && eng.getEmail().equalsIgnoreCase(cityHead.getEmail())) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                "The engineer who performed the inspection cannot be appointed as Validator for the same inspection.");
                    }
                });
            }
            vName = cityHead.getName();
            vEmail = cityHead.getEmail();
            vNumber = "CH-" + cityHead.getId();
            if (cityHead.getCity() != null && !cityHead.getCity().isBlank()) {
                vCity = cityHead.getCity();
            }
            booking.setValidatorUserId(cityHead.getId());
            booking.setValidatorEmployeeNumber(null);
            booking.setValidatorName(vName);
        } else if (validatorEmployeeNumber != null && !validatorEmployeeNumber.isBlank()) {
            if (booking.getEngineerEmployeeNumber() != null
                    && booking.getEngineerEmployeeNumber().equalsIgnoreCase(validatorEmployeeNumber.trim())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "The engineer who performed the inspection cannot be appointed as Validator for the same inspection.");
            }
            Engineer eng = engineerRepository.findByEmployeeNumber(validatorEmployeeNumber.trim())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Engineer not found: " + validatorEmployeeNumber));
            if (eng.getEmploymentStatus() != 0 || (eng.getExitStatus() != 0 && eng.getExitStatus() != 1)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only active Engineers can become Validator.");
            }
            vName = eng.getName();
            vEmail = eng.getEmail();
            vNumber = eng.getEmployeeNumber();
            if (eng.getMappedCity() != null && !eng.getMappedCity().isBlank()) {
                vCity = eng.getMappedCity();
            }
            booking.setValidatorEmployeeNumber(eng.getEmployeeNumber());
            booking.setValidatorUserId(null);
            booking.setValidatorName(vName);
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a City Lead or Engineer as Validator.");
        }

        if ("INSPECTION_DONE".equals(booking.getStatus()) || "COMPLETED".equals(booking.getStatus())) {
            booking.setStatus("VALIDATOR_ALLOTTED");
        }
        booking.setUpdatedAt(Instant.now());
        Booking saved = bookingRepository.save(booking);

        final String finalVName = vName;
        final String finalVEmail = vEmail;
        final String finalVNumber = vNumber;
        final String finalVCity = vCity;
        leadRepository.findById(booking.getLeadId()).ifPresent(lead ->
                adminPortalSyncService.notifyValidatorAssigned(lead, saved, finalVName, finalVEmail, finalVNumber, finalVCity)
        );

        return saved;
    }

    private String buildPropertyLabel(Lead lead, String fallbackCity) {
        if (lead.getProjectName() != null && !lead.getProjectName().trim().isEmpty()) {
            String flat = (lead.getFlatNo() != null && !lead.getFlatNo().trim().isEmpty())
                    ? " - " + lead.getFlatNo().trim()
                    : "";
            return lead.getProjectName().trim() + flat;
        }
        return fallbackCity != null ? fallbackCity : "Your Property";
    }
}
