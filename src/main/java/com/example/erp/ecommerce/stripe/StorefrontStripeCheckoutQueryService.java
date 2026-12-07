package com.example.erp.ecommerce.stripe;

import com.example.erp.ecommerce.order.OnlineOrder;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Provides read-only access to the local state of Stripe checkout attempts. */
@Service
public class StorefrontStripeCheckoutQueryService {

    private final StorefrontStripeCheckoutRepository checkouts;

    StorefrontStripeCheckoutQueryService(StorefrontStripeCheckoutRepository checkouts) {
        this.checkouts = checkouts;
    }

    @Transactional(readOnly = true)
    public Map<UUID, String> statusesFor(List<OnlineOrder> orders) {
        if (orders.isEmpty()) {
            return Map.of();
        }
        return checkouts.findByOrderIdIn(orders.stream().map(OnlineOrder::getId).toList())
                .stream()
                .collect(Collectors.toMap(checkout -> checkout.orderId, checkout -> checkout.status));
    }

    @Transactional(readOnly = true)
    public String statusFor(UUID orderId) {
        return checkouts.findByOrderId(orderId).map(checkout -> checkout.status).orElse(null);
    }

    @Transactional(readOnly = true)
    public boolean hasActiveCheckout(UUID orderId) {
        return checkouts.findByOrderId(orderId)
                .filter(checkout -> !"EXPIRED".equals(checkout.status))
                .isPresent();
    }
}
