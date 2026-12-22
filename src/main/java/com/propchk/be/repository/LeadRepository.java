package com.propchk.be.repository;

import com.propchk.be.entity.Lead;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface LeadRepository extends JpaRepository<Lead, Long> {

    Optional<Lead> findByZohoLeadId(String zohoLeadId);
    
    Optional<Lead> findByEmail(String email);

    Optional<Lead> findFirstByEmailIgnoreCase(String email);

    List<Lead> findByPhoneEndingWith(String phoneDigits);

    List<Lead> findByCity(String city);

    Optional<Lead> findTopByZohoModifiedTimeIsNotNullOrderByZohoModifiedTimeDesc();

    @org.springframework.data.jpa.repository.Query("SELECT l FROM Lead l WHERE " +
       "(:city = '' OR (:city != 'Others' AND LOWER(TRIM(l.city)) = LOWER(:city)) OR (:city = 'Others' AND LOWER(TRIM(l.city)) NOT IN ('hyderabad', 'bangalore', 'pune', 'mumbai', 'delhi ncr', 'chennai'))) AND " +
       "(:owner = '' OR LOWER(TRIM(l.leadOwner)) = LOWER(:owner)) AND " +
       "(:search = '' OR LOWER(l.customerName) LIKE LOWER(CONCAT('%', :search, '%')) " +
       "  OR LOWER(l.email) LIKE LOWER(CONCAT('%', :search, '%')) " +
       "  OR l.phone LIKE CONCAT('%', :search, '%')) AND " +
       "(:bFilter = 'ALL' OR " +
       "  (:bFilter = 'UNBOOKED' AND NOT EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id)) OR " +
       "  (:bFilter = 'PENDING_ENGINEER' AND EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id AND b.status IN ('PENDING_ENGINEER_ASSIGNMENT', 'PENDING_APPROVAL'))) OR " +
       "  (:bFilter = 'ENGINEER_ALLOTTED' AND EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id AND b.status IN ('CONFIRMED', 'CONFLICT'))) OR " +
       "  (:bFilter = 'INSPECTION_DONE' AND EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id AND b.status IN ('INSPECTION_DONE', 'COMPLETED'))) OR " +
       "  (:bFilter = 'VALIDATOR_ALLOTTED' AND EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id AND b.status = 'VALIDATOR_ALLOTTED')) OR " +
       "  (:bFilter = 'VALIDATION_DONE' AND EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id AND b.status IN ('VALIDATION_DONE', 'APPROVED'))) OR " +
       "  (:bFilter = 'REPORT_SENT' AND EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id AND b.status = 'REPORT_SENT')) OR " +
       "  (:bFilter = 'RECHECK' AND EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id AND b.bookingType = 'REINSPECTION')) OR " +
       "  (:bFilter = 'POSTPONED' AND EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id AND b.status = 'POSTPONED') AND NOT EXISTS (SELECT b2 FROM Booking b2 WHERE b2.leadId = l.id AND b2.status IN ('PENDING_ENGINEER_ASSIGNMENT', 'PENDING_APPROVAL', 'CONFIRMED', 'CONFLICT', 'INSPECTION_DONE', 'COMPLETED', 'VALIDATION_DONE', 'APPROVED', 'REPORT_SENT'))) OR " +
       "  (:bFilter = 'CANCELLED' AND EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id AND b.status = 'CANCELLED') AND NOT EXISTS (SELECT b2 FROM Booking b2 WHERE b2.leadId = l.id AND b2.status IN ('PENDING_ENGINEER_ASSIGNMENT', 'PENDING_APPROVAL', 'CONFIRMED', 'CONFLICT', 'INSPECTION_DONE', 'COMPLETED', 'VALIDATION_DONE', 'APPROVED', 'REPORT_SENT', 'POSTPONED'))) OR " +
       "  (:bFilter = 'POSTPONED_CANCELLED' AND EXISTS (SELECT b FROM Booking b WHERE b.leadId = l.id AND b.status IN ('CANCELLED', 'POSTPONED')) AND NOT EXISTS (SELECT b2 FROM Booking b2 WHERE b2.leadId = l.id AND b2.status IN ('PENDING_ENGINEER_ASSIGNMENT', 'PENDING_APPROVAL', 'CONFIRMED', 'CONFLICT', 'INSPECTION_DONE', 'COMPLETED', 'VALIDATION_DONE', 'APPROVED', 'REPORT_SENT'))) " +
       ") ORDER BY l.id DESC")
    List<Lead> searchLeads(@org.springframework.data.repository.query.Param("city") String city,
                           @org.springframework.data.repository.query.Param("search") String search,
                           @org.springframework.data.repository.query.Param("bFilter") String bookingFilter,
                           @org.springframework.data.repository.query.Param("owner") String owner);
}
