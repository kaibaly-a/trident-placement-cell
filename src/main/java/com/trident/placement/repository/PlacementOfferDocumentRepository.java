package com.trident.placement.repository;

import com.trident.placement.entity.PlacementOfferDocument;
import com.trident.placement.entity.PlacementOfferDocument.Type;
import com.trident.placement.entity.PlacementOfferDocument.Verification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PlacementOfferDocumentRepository extends JpaRepository<PlacementOfferDocument, Long> {

    List<PlacementOfferDocument> findByOfferIdAndDeletedAtIsNullOrderByUploadedAtDesc(Long offerId);

    /** Scoped lookup: a document of another offer is simply "not found". */
    Optional<PlacementOfferDocument> findByIdAndOfferIdAndDeletedAtIsNull(Long id, Long offerId);

    /**
     * Uses ROWNUM instead of derived first-result pagination, which is not supported by Oracle 11g.
     */
    @Query(value = """
            SELECT * FROM (
                SELECT pod.*
                FROM PLACEMENT_OFFER_DOCUMENT pod
                WHERE pod.OFFER_ID = :offerId
                  AND pod.DOCUMENT_TYPE = :documentType
                  AND pod.DELETED_AT IS NULL
            )
            WHERE ROWNUM <= 1
            """, nativeQuery = true)
    Optional<PlacementOfferDocument> findFirstByOfferIdAndDocumentTypeAndDeletedAtIsNull(
            @Param("offerId") Long offerId, @Param("documentType") String documentType);

    @Query("""
            SELECT COUNT(pod) > 0
            FROM PlacementOfferDocument pod
            WHERE pod.offerId = :offerId
              AND pod.documentType = :documentType
              AND pod.verificationStatus = :status
              AND pod.deletedAt IS NULL
            """)
    boolean existsByOfferIdAndDocumentTypeAndVerificationStatusAndDeletedAtIsNull(
            @Param("offerId") Long offerId, @Param("documentType") Type documentType,
            @Param("status") Verification status);
}
