package com.trident.placement.service.placement;

import com.trident.placement.entity.PlacementOfferAudit;
import com.trident.placement.repository.PlacementOfferAuditRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;

/** Writes history entries in the caller's transaction, so a change and its record commit together. */
@Component
@RequiredArgsConstructor
public class OfferAudit {

    private final PlacementOfferAuditRepository repository;

    public void event(Long offerId, String action, String detail, String reason, String actor) {
        write(offerId, action, null, null, detail, reason, actor);
    }

    /** Records nothing when the value did not change. */
    public void change(Long offerId, String action, String field, Object before, Object after, String reason, String actor) {
        if (Objects.equals(before, after)) return;
        write(offerId, action, field, str(before), str(after), reason, actor);
    }

    private void write(Long offerId, String action, String field, String before, String after, String reason, String actor) {
        repository.save(PlacementOfferAudit.builder()
                .offerId(offerId).action(action).fieldName(field)
                .oldValue(before).newValue(after).reason(reason).actor(actor)
                .build());
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = o instanceof java.math.BigDecimal b ? b.toPlainString() : String.valueOf(o);
        return s.length() > 1000 ? s.substring(0, 1000) : s;
    }
}
