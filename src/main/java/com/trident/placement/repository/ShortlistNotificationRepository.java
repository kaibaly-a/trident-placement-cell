package com.trident.placement.repository;

import com.trident.placement.entity.ShortlistNotification;
import com.trident.placement.enums.ShortlistStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface ShortlistNotificationRepository extends JpaRepository<ShortlistNotification, Long> {

    @Query("""
            SELECT sn FROM ShortlistNotification sn
            WHERE sn.application.id = :applicationId
            ORDER BY sn.createdAt DESC
            """)
    List<ShortlistNotification> findByApplicationId(@Param("applicationId") Long applicationId);

    @Query("""
            SELECT sn FROM ShortlistNotification sn
            WHERE sn.application.id = :applicationId
              AND sn.round = :round
              AND sn.statusNotified = :status
            """)
    List<ShortlistNotification> findByApplicationIdAndRoundAndStatus(
            @Param("applicationId") Long applicationId,
            @Param("round") String round,
            @Param("status") ShortlistStatus status);

    @Query("""
            SELECT sn FROM ShortlistNotification sn
            JOIN FETCH sn.application a
            JOIN FETCH a.drive d
            WHERE a.regdno = :regdno
            ORDER BY sn.sentAt DESC
            """)
    List<ShortlistNotification> findByApplication_Regdno(@Param("regdno") String regdno);

    @Query("""
            SELECT COUNT(sn) FROM ShortlistNotification sn
            WHERE sn.application.regdno = :regdno AND sn.readAt IS NULL
            """)
    long countUnread(@Param("regdno") String regdno);

    /** One notification, only if it belongs to this student. */
    @Query("""
            SELECT sn FROM ShortlistNotification sn
            WHERE sn.id = :id AND sn.application.regdno = :regdno
            """)
    Optional<ShortlistNotification> findOwned(@Param("id") Long id, @Param("regdno") String regdno);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE ShortlistNotification sn SET sn.readAt = :now, sn.updatedAt = :now
            WHERE sn.readAt IS NULL
              AND sn.application.id IN (SELECT a.id FROM Application a WHERE a.regdno = :regdno)
            """)
    int markAllRead(@Param("regdno") String regdno, @Param("now") LocalDateTime now);
}
