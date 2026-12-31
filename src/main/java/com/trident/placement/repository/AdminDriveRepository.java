package com.trident.placement.repository;

import com.trident.placement.entity.Drive;
import com.trident.placement.enums.DriveStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;

/**
 * Admin-specific drive queries.
 *
 * NOTE: This repository manages the same Drive entity as DriveRepository.
 * Spring Data JPA allows multiple repositories for the same entity.
 * AdminDriveRepository adds admin-only aggregate queries (counts per drive)
 * without modifying the student-facing DriveRepository.
 *
 * Both repositories are valid Spring beans — Spring Data creates separate
 * proxy instances. There is no conflict.
 */
@Repository
public interface AdminDriveRepository extends JpaRepository<Drive, Long> {

    /**
     * Native condition on "DRIVES d": the drive is for batch :yop. That is the batch it was created for;
     * older drives without one count for the batches of the students assigned to or applied for them.
     */
    String FOR_BATCH = """
            (d.PASSOUT_YEAR = :yop OR (d.PASSOUT_YEAR IS NULL AND (
                EXISTS (SELECT 1 FROM eligible_drives fe JOIN STUDENT fs ON fs.REGDNO = fe.regdno
                        WHERE fe.drive_id = d.ID AND fs.DEGREE_YOP = :yop)
                OR EXISTS (SELECT 1 FROM applications fa JOIN STUDENT fs ON fs.REGDNO = fa.regdno
                           WHERE fa.drive_id = d.ID AND fs.DEGREE_YOP = :yop))))
            """;

    @Query(nativeQuery = true, value = "SELECT d.ID FROM DRIVES d WHERE " + FOR_BATCH)
    List<Number> findIdsForBatch(@Param("yop") Long yop);

    /**
     * Returns aggregate application counts per drive in ONE query.
     * Used to build AdminDriveResponse without N+1 queries.
     *
     * Returns List of Object[]:
     *   [0] = drive ID        (Long)
     *   [1] = total apps      (Long)
     *   [2] = shortlisted     (Long)
     *   [3] = approved        (Long)
     */
    @Query("""
            SELECT d.id,
                   COUNT(a.id),
                   SUM(CASE WHEN a.status = com.trident.placement.enums.ApplicationStatus.SHORTLISTED THEN 1 ELSE 0 END),
                   SUM(CASE WHEN a.status = com.trident.placement.enums.ApplicationStatus.APPROVED    THEN 1 ELSE 0 END)
            FROM Drive d
            LEFT JOIN Application a ON a.drive.id = d.id
            GROUP BY d.id
            """)
    List<Object[]> findAllDrivesWithCounts();

    /** Edits of one drive wait for each other. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM Drive d WHERE d.id = :id")
    java.util.Optional<Drive> findLockedById(@Param("id") Long id);

    /*
     * Drive lists for Drive Management, with branch rows fetched in the same query
     * (avoids one lazy query per drive). "Active" = deadline today or later, the same
     * rule the Drive Management page uses for its Active / Closed labels.
     */
    @Query("SELECT DISTINCT d FROM Drive d LEFT JOIN FETCH d.eligibilityRows WHERE d.lastDate >= :today")
    List<Drive> findActiveWithBranches(@Param("today") java.time.LocalDate today);

    @Query("SELECT DISTINCT d FROM Drive d LEFT JOIN FETCH d.eligibilityRows WHERE d.lastDate < :today")
    List<Drive> findClosedWithBranches(@Param("today") java.time.LocalDate today);

    @Query("SELECT DISTINCT d FROM Drive d LEFT JOIN FETCH d.eligibilityRows")
    List<Drive> findAllWithBranches();

    /**
     * Application counts for a single drive.
     * Returns single Object[]:
     *   [0] = total apps  (Long)
     *   [1] = shortlisted (Long)
     *   [2] = approved    (Long)
     */
    @Query("""
            SELECT COUNT(a.id),
                   SUM(CASE WHEN a.status = com.trident.placement.enums.ApplicationStatus.SHORTLISTED THEN 1 ELSE 0 END),
                   SUM(CASE WHEN a.status = com.trident.placement.enums.ApplicationStatus.APPROVED    THEN 1 ELSE 0 END)
            FROM Application a
            WHERE a.drive.id = :driveId
            """)
    List<Object[]> findApplicationCountsByDriveId(@Param("driveId") Long driveId);

    /**
     * Count drives by status — used in admin stats.
     */
    long countByStatus(DriveStatus status);

    /**
     * Returns all drive IDs — lightweight query used for bulk eligibility recompute.
     */
    @Query("SELECT d.id FROM Drive d")
    List<Long> findAllIds();

    /**
     * OPEN drives with their eligibility rows, nearest deadline first. Drives without rows are left
     * out: nobody is eligible for them. EligibilityRules decides which ones fit a student.
     */
    @Query("""
        SELECT DISTINCT d FROM Drive d
        JOIN FETCH d.eligibilityRows
        WHERE d.status = com.trident.placement.enums.DriveStatus.OPEN
        ORDER BY d.lastDate ASC
        """)
    List<Drive> findOpenWithEligibility();

    /** DRIVE_BRANCHES is no longer used, but its rows still block deleting drives created back then. */
    @org.springframework.data.jpa.repository.Modifying
    @Query(nativeQuery = true, value = "DELETE FROM DRIVE_BRANCHES WHERE DRIVE_ID = :driveId")
    void deleteOldBranches(@Param("driveId") Long driveId);
}
