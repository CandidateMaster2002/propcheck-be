package com.propchk.be.repository;

import com.propchk.be.entity.Engineer;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface EngineerRepository extends JpaRepository<Engineer, Long> {

    Optional<Engineer> findByEmployeeNumber(String employeeNumber);

    /** All active QC engineers in a mapped city (includes notice period exitStatus = 1) */
    List<Engineer> findByMappedCityAndEmploymentStatusAndExitStatusIn(
            String mappedCity, int employmentStatus, List<Integer> exitStatuses);

    /** All active QC engineers across all cities (includes notice period exitStatus = 1) */
    List<Engineer> findByEmploymentStatusAndExitStatusIn(int employmentStatus, List<Integer> exitStatuses);

    default List<Engineer> findActiveByCity(String mappedCity) {
        return findByMappedCityAndEmploymentStatusAndExitStatusIn(mappedCity, 0, List.of(0, 1));
    }

    default List<Engineer> findAllActive() {
        return findByEmploymentStatusAndExitStatusIn(0, List.of(0, 1));
    }

    /** Legacy exact-exitStatus signatures */
    List<Engineer> findByMappedCityAndEmploymentStatusAndExitStatus(
            String mappedCity, int employmentStatus, int exitStatus);

    List<Engineer> findByEmploymentStatusAndExitStatus(int employmentStatus, int exitStatus);
}
