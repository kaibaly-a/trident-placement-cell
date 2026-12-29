package com.trident.placement.repository;

import com.trident.placement.entity.StudentNotification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface StudentNotificationRepository extends JpaRepository<StudentNotification, Long> {

    @Query("SELECT n FROM StudentNotification n JOIN FETCH n.drive WHERE n.regdno = :regdno")
    List<StudentNotification> findWithDrive(@Param("regdno") String regdno);

    long countByRegdnoAndReadAtIsNull(String regdno);

    Optional<StudentNotification> findByIdAndRegdno(Long id, String regdno);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE StudentNotification n SET n.readAt = :now WHERE n.regdno = :regdno AND n.readAt IS NULL")
    int markAllRead(@Param("regdno") String regdno, @Param("now") LocalDateTime now);

    /** Which of these students were already told about this drive. At most 1000 regdnos per call (Oracle). */
    @Query("""
            SELECT n.regdno FROM StudentNotification n
            WHERE n.drive.id = :driveId AND n.type = com.trident.placement.entity.StudentNotification.Type.DRIVE_PUBLISHED
              AND n.regdno IN :regdnos
            """)
    List<String> findTold(@Param("driveId") Long driveId, @Param("regdnos") Collection<String> regdnos);

    /**
     * One statement for a whole drive list (hundreds of students). Only students on the drive's list
     * who were never told about this drive get a row. At most 1000 regdnos per call (Oracle).
     */
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            INSERT INTO STUDENT_NOTIFICATION (NOTIFICATION_ID, REGDNO, TYPE, DRIVE_ID, CREATED_AT)
            SELECT SEQ_STUDENT_NOTIFICATION.NEXTVAL, e.REGDNO, 'DRIVE_PUBLISHED', e.DRIVE_ID, :now
            FROM ELIGIBLE_DRIVES e
            WHERE e.DRIVE_ID = :driveId AND e.REGDNO IN (:regdnos)
              AND NOT EXISTS (SELECT 1 FROM STUDENT_NOTIFICATION n
                              WHERE n.DRIVE_ID = e.DRIVE_ID AND n.REGDNO = e.REGDNO AND n.TYPE = 'DRIVE_PUBLISHED')
            """)
    int insertForDrive(@Param("driveId") Long driveId, @Param("regdnos") Collection<String> regdnos,
                       @Param("now") LocalDateTime now);

    /** One message per student about an edited drive. At most 1000 regdnos per call (Oracle). */
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            INSERT INTO STUDENT_NOTIFICATION (NOTIFICATION_ID, REGDNO, TYPE, DRIVE_ID, DETAIL, CREATED_AT)
            SELECT SEQ_STUDENT_NOTIFICATION.NEXTVAL, s.REGDNO, 'DRIVE_UPDATED', :driveId, :detail, :now
            FROM STUDENT s WHERE s.REGDNO IN (:regdnos)
            """)
    int insertDriveUpdated(@Param("driveId") Long driveId, @Param("regdnos") Collection<String> regdnos,
                           @Param("detail") String detail, @Param("now") LocalDateTime now);
}
