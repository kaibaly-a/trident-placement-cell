package com.trident.placement.service.placement;

import com.trident.placement.enums.ApplicationStatus;
import com.trident.placement.repository.PlacementOfferRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Keeps the existing application status and the offer record consistent: a selection cannot be
 * undone while the student still holds a live offer for it.
 */
@Component
@RequiredArgsConstructor
public class OfferGuard {

    private final PlacementOfferRepository offers;

    public void beforeStatusChange(Long applicationId, ApplicationStatus from, ApplicationStatus to) {
        if (from != ApplicationStatus.APPROVED || to == ApplicationStatus.APPROVED) return;
        offers.findByApplicationId(applicationId)
                .filter(o -> OfferRules.isActive(o.getOfferStatus()))
                .ifPresent(o -> {
                    throw new IllegalStateException("This student has a recorded offer for this drive. "
                            + "Mark the offer as Declined or Withdrawn in Placed Students first.");
                });
    }
}
