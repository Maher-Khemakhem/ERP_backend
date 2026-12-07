package com.example.erp.ecommerce.order;

import com.example.erp.ecommerce.stripe.StorefrontStripeCheckoutQueryService;

import com.example.erp.inventory.InventoryService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Owns cancellation, expiration, fulfilment, and pickup workflows. */
@Service
public class StorefrontOrderLifecycleService {

    private final StorefrontCustomerIdentity customers;
    private final OnlineOrderRepository orders;
    private final StorefrontStripeCheckoutQueryService stripeCheckouts;
    private final InventoryService inventory;

    StorefrontOrderLifecycleService(StorefrontCustomerIdentity customers,
                                    OnlineOrderRepository orders,
                                    StorefrontStripeCheckoutQueryService stripeCheckouts,
                                    InventoryService inventory) {
        this.customers = customers;
        this.orders = orders;
        this.stripeCheckouts = stripeCheckouts;
        this.inventory = inventory;
    }

    @Transactional
    public OnlineOrder cancelPendingOrder(String username, UUID orderId) {
        OnlineOrder order = orders.findByIdAndCustomerId(orderId, customers.customerId(username))
                .orElseThrow(() -> new IllegalArgumentException("Online order not found: " + orderId));
        return cancelPendingOrder(order);
    }

    @Transactional
    public OnlineOrder cancelPendingOrderForStaff(UUID orderId) {
        OnlineOrder order = requireOrder(orderId);
        return cancelPendingOrder(order);
    }

    @Transactional(readOnly = true)
    public List<UUID> findDueOrderIds(Instant deadline) {
        return orders.findDueOrderIds(OnlineOrderStatus.PENDING_PAYMENT, deadline);
    }

    @Transactional
    public boolean expirePendingOrder(UUID orderId) {
        OnlineOrder order = orders.findById(orderId).orElse(null);
        if (order == null || !order.expireIfDue(Instant.now())) {
            return false;
        }
        releaseReservedStock(order);
        orders.save(order);
        return true;
    }

    @Transactional
    public OnlineOrder advanceFulfillment(UUID orderId, OnlineOrderStatus nextStatus) {
        OnlineOrder order = requireOrder(orderId);
        order.advanceFulfillment(nextStatus);
        return orders.save(order);
    }

    @Transactional
    public OnlineOrder completePickup(UUID orderId, String code, String staffUsername) {
        OnlineOrder order = requireOrder(orderId);
        order.completePickup(code, staffUsername);
        return orders.save(order);
    }

    private OnlineOrder cancelPendingOrder(OnlineOrder order) {
        if (stripeCheckouts.hasActiveCheckout(order.getId())) {
            throw new IllegalStateException("An active Stripe Checkout cannot be cancelled from the store");
        }
        Instant now = Instant.now();
        if (order.expireIfDue(now) || order.cancelPendingPayment(now)) {
            releaseReservedStock(order);
        }
        return orders.save(order);
    }

    private OnlineOrder requireOrder(UUID orderId) {
        return orders.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Online order not found: " + orderId));
    }

    private void releaseReservedStock(OnlineOrder order) {
        order.getLines().forEach(line ->
                inventory.releaseReservation(line.getProductId(), line.getQuantity()));
    }
}
