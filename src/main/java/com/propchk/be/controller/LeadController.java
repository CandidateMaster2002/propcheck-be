package com.propchk.be.controller;

import com.propchk.be.entity.Lead;
import com.propchk.be.repository.LeadRepository;
import com.propchk.be.service.ZohoLeadSyncService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/leads")
public class LeadController {

    private final ZohoLeadSyncService zohoLeadSyncService;
    private final LeadRepository leadRepository;
    private final com.propchk.be.repository.BookingRepository bookingRepository;
    private final com.propchk.be.repository.EngineerRepository engineerRepository;
    private final com.propchk.be.repository.UserRepository userRepository;
    private final com.propchk.be.service.EmailService emailService;
    private final com.propchk.be.service.ZohoWriteBackService zohoWriteBackService;

    public LeadController(ZohoLeadSyncService zohoLeadSyncService, 
                          LeadRepository leadRepository,
                          com.propchk.be.repository.BookingRepository bookingRepository,
                          com.propchk.be.repository.EngineerRepository engineerRepository,
                          com.propchk.be.repository.UserRepository userRepository,
                          com.propchk.be.service.EmailService emailService,
                          com.propchk.be.service.ZohoWriteBackService zohoWriteBackService) {
        this.zohoLeadSyncService = zohoLeadSyncService;
        this.leadRepository = leadRepository;
        this.bookingRepository = bookingRepository;
        this.engineerRepository = engineerRepository;
        this.userRepository = userRepository;
        this.emailService = emailService;
        this.zohoWriteBackService = zohoWriteBackService;
    }

    @PostMapping("/sync")
    public ResponseEntity<Map<String, Integer>> syncLeads(
            @RequestParam(required = false, defaultValue = "false") boolean force,
            @RequestParam(required = false, defaultValue = "false") boolean resetBookings,
            @RequestParam(required = false, defaultValue = "false") boolean resetAll,
            @RequestParam(required = false, defaultValue = "0") int limit) {
        if (resetAll) {
            bookingRepository.deleteAllInBatch();
            leadRepository.deleteAllInBatch();
            userRepository.deleteAllInBatch(userRepository.findByRole(com.propchk.be.entity.Role.CUSTOMER));
        } else if (resetBookings) {
            bookingRepository.deleteAllInBatch();
        }
        int count = zohoLeadSyncService.syncLeadWonRecords(force, limit);
        return ResponseEntity.ok(Map.of("synced", count));
    }

    @GetMapping("/debug")
    public ResponseEntity<Object> debugLeads() {
        return ResponseEntity.ok(zohoLeadSyncService.getRawLeads());
    }

    @GetMapping
    public ResponseEntity<List<Lead>> listLeads(
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "ALL") String bookingFilter,
            @RequestParam(required = false) Boolean unbookedOnly,
            @RequestParam(required = false) String owner) {
        
        String finalCity = (city != null && !city.trim().isEmpty()) ? city.trim() : "";
        String finalSearch = (search != null && !search.trim().isEmpty()) ? search.trim() : "";
        String finalOwner = (owner != null && !owner.trim().isEmpty()) ? owner.trim() : "";
        
        // Backwards compatibility for the checkbox if the FE still sends it
        String finalFilter = bookingFilter;
        if (Boolean.TRUE.equals(unbookedOnly)) {
            finalFilter = "UNBOOKED";
        }
        
        List<Lead> leads = leadRepository.searchLeads(finalCity, finalSearch, finalFilter, finalOwner);

        enrichLeadsWithBookingStatus(leads);
        return ResponseEntity.ok(leads);
    }

    private void enrichLeadsWithBookingStatus(List<Lead> leads) {
        if (leads == null || leads.isEmpty()) return;

        java.util.List<Long> leadIds = leads.stream().map(Lead::getId).collect(java.util.stream.Collectors.toList());
        java.util.List<com.propchk.be.entity.Booking> activeBookings = bookingRepository.findActiveBookingsByLeadIds(leadIds);

        java.util.Map<Long, com.propchk.be.entity.Booking> bookingMap = new java.util.HashMap<>();
        java.util.Map<Long, Long> inspectionBookingIdMap = new java.util.HashMap<>();
        java.util.Map<Long, Long> reInspectionBookingIdMap = new java.util.HashMap<>();
        for (com.propchk.be.entity.Booking b : activeBookings) {
            com.propchk.be.entity.Booking existing = bookingMap.get(b.getLeadId());
            if (existing == null || (b.getId() != null && existing.getId() != null && b.getId() > existing.getId())) {
                bookingMap.put(b.getLeadId(), b);
            }
            if ("REINSPECTION".equalsIgnoreCase(b.getBookingType())) {
                reInspectionBookingIdMap.putIfAbsent(b.getLeadId(), b.getId());
            } else {
                inspectionBookingIdMap.putIfAbsent(b.getLeadId(), b.getId());
            }
        }

        java.util.List<com.propchk.be.entity.Booking> inactiveBookings = bookingRepository.findCancelledOrPostponedBookingsByLeadIds(leadIds);
        java.util.Map<Long, com.propchk.be.entity.Booking> inactiveMap = new java.util.HashMap<>();
        for (com.propchk.be.entity.Booking b : inactiveBookings) {
            if (!inactiveMap.containsKey(b.getLeadId())) {
                inactiveMap.put(b.getLeadId(), b);
            }
        }

        java.util.Map<String, String> engineerNameByEmpNo = new java.util.HashMap<>();
        engineerRepository.findAll().forEach(eng -> {
            if (eng.getEmployeeNumber() != null && eng.getName() != null) {
                engineerNameByEmpNo.put(eng.getEmployeeNumber(), eng.getName());
            }
        });

        for (Lead l : leads) {
            l.setInspectionBookingId(inspectionBookingIdMap.get(l.getId()));
            l.setReInspectionBookingId(reInspectionBookingIdMap.get(l.getId()));
            com.propchk.be.entity.Booking b = bookingMap.get(l.getId());
            if (b != null) {
                l.setCurrentBookingStatus(b.getStatus());
                l.setCurrentAssignedEngineer(b.getEngineerEmployeeNumber());
                l.setCurrentBookingId(b.getId());
                l.setCurrentBookingType(b.getBookingType());
                if (b.getValidatorName() != null && !b.getValidatorName().isBlank()) {
                    l.setValidatorName(b.getValidatorName());
                }
                if (b.getEngineerEmployeeNumber() != null) {
                    String engName = engineerNameByEmpNo.get(b.getEngineerEmployeeNumber());
                    if (engName != null) {
                        l.setInspectionDoneBy(engName);
                    }
                }
                if (l.getInspectionDateAndTime() == null || l.getInspectionDateAndTime().trim().isEmpty()) {
                    l.setInspectionDateAndTime(b.getDate() + " " + b.getSlotTime());
                }
            } else {
                com.propchk.be.entity.Booking inb = inactiveMap.get(l.getId());
                if (inb != null && "POSTPONED".equals(inb.getStatus())) {
                    l.setCurrentBookingStatus("POSTPONED");
                    l.setCurrentBookingId(inb.getId());
                    l.setCurrentBookingType(inb.getBookingType());
                } else if (inb != null) {
                    l.setCurrentBookingStatus("CANCELLED");
                    l.setCurrentBookingId(inb.getId());
                    l.setCurrentBookingType(inb.getBookingType());
                } else {
                    l.setCurrentBookingStatus("NOT_SCHEDULED");
                }
            }
        }
    }

    @GetMapping("/{id}")
    public ResponseEntity<Lead> getLeadById(@PathVariable Long id) {
        return leadRepository.findById(id)
                .map(lead -> {
                    enrichLeadsWithBookingStatus(List.of(lead));
                    return ResponseEntity.ok(lead);
                })
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/me")
    public ResponseEntity<Lead> getMyLeadData(@RequestParam String email) {
        return leadRepository.findByEmail(email)
                .map(lead -> {
                    enrichLeadsWithBookingStatus(List.of(lead));
                    return ResponseEntity.ok(lead);
                })
                .orElse(ResponseEntity.notFound().build());
    }

    @org.springframework.web.bind.annotation.PatchMapping("/{id}/remarks")
    public ResponseEntity<Lead> updateRemarks(@PathVariable Long id, @org.springframework.web.bind.annotation.RequestBody java.util.Map<String, String> payload) {
        return leadRepository.findById(id).map(lead -> {
            lead.setRemarks(payload.get("remarks"));
            Lead saved = leadRepository.save(lead);
            zohoWriteBackService.pushLeadUpdateAsync(saved);
            return ResponseEntity.ok(saved);
        }).orElse(ResponseEntity.notFound().build());
    }

    /**
     * Send (or resend) customer portal login credentials to the lead's email.
     * Creates the CUSTOMER user account if it doesn't exist yet.
     */
    @PostMapping("/{id}/send-credentials")
    public ResponseEntity<?> sendCredentials(@PathVariable Long id) {
        return leadRepository.findById(id).map(lead -> {
            if (lead.getEmail() == null || lead.getEmail().trim().isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of(
                        "status", false,
                        "error", "Lead does not have an email address"
                ));
            }
            String email = lead.getEmail().trim();
            com.propchk.be.entity.User customerUser = userRepository.findByEmail(email).orElseGet(() -> {
                com.propchk.be.entity.User u = new com.propchk.be.entity.User();
                u.setName(lead.getCustomerName() != null ? lead.getCustomerName() : "Customer");
                u.setEmail(email);
                u.setPassword("123password");
                u.setRole(com.propchk.be.entity.Role.CUSTOMER);
                u.setCity(lead.getCity());
                return userRepository.save(u);
            });

            String propertyName = lead.getProjectName() != null ? lead.getProjectName() : "Your Property";
            boolean sent = emailService.sendCustomerWelcomeEmail(
                    email,
                    customerUser.getName(),
                    propertyName,
                    customerUser.getPassword(),
                    true
            );

            if (!sent) {
                return ResponseEntity.status(500).body(Map.of(
                        "status", false,
                        "error", "Failed to send email via SMTP. Check backend logs."
                ));
            }

            return ResponseEntity.ok(Map.of(
                    "status", true,
                    "email", email,
                    "message", "Login credentials sent to " + email
            ));
        }).orElse(ResponseEntity.notFound().build());
    }
}
