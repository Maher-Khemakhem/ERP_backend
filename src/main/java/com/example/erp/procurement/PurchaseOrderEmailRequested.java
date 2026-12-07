package com.example.erp.procurement;

import com.example.erp.shared.DomainEvent;

import java.time.Instant;
import java.util.UUID;

/**
 * Published when a placed purchase order must be e-mailed to its supplier (on placing it, or on a re-send).
 * {@code requestedAt} identifies the request, so a retried or superseded event sends nothing.
 */
public record PurchaseOrderEmailRequested(
        UUID eventId,
        Instant occurredAt,
        UUID purchaseOrderId,
        Instant requestedAt
) implements DomainEvent {

    public static PurchaseOrderEmailRequested of(UUID purchaseOrderId, Instant requestedAt) {
        return new PurchaseOrderEmailRequested(UUID.randomUUID(), Instant.now(), purchaseOrderId, requestedAt);
    }
}
