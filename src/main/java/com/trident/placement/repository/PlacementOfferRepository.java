package com.trident.placement.repository;

import com.trident.placement.entity.PlacementOffer;
import com.trident.placement.enums.OfferStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PlacementOfferRepository extends JpaRepository<PlacementOffer, Long> {

    Optional<PlacementOffer> findByApplicationId(Long applicationId);

    List<PlacementOffer> findByRegdno(String regdno);

    /**
     * Locks the offer row until the transaction ends. The TPO and the student can both change an
     * offer's letter, so document changes and offer verification take turns.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM PlacementOffer o WHERE o.id = :id")
    Optional<PlacementOffer> lockById(@Param("id") Long id);

    List<PlacementOffer> findByRegdnoAndOfferStatus(String regdno, OfferStatus offerStatus);
}
