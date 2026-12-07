package com.example.erp.ecommerce.order;

import com.example.erp.ecommerce.OnlineOrderConfirmed;
import com.example.erp.ecommerce.stripe.StorefrontStripeCheckout;
import com.example.erp.ecommerce.stripe.StorefrontStripeCheckoutRepository;

import com.example.erp.inventory.InventoryService;
import com.example.erp.shared.Money;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Owns online-order payment preparation and confirmation. */
@Service
public class StorefrontOrderPaymentService {

    private final StorefrontCustomerIdentity customers;
    private final OnlineOrderRepository orders;
    private final StorefrontStripeCheckoutRepository stripeCheckouts;
    private final InventoryService inventory;
    private final ApplicationEventPublisher events;

    StorefrontOrderPaymentService(StorefrontCustomerIdentity customers,
                                  OnlineOrderRepository orders,
                                  StorefrontStripeCheckoutRepository stripeCheckouts,
                                  InventoryService inventory,
                                  ApplicationEventPublisher events) {
        this.customers = customers;
        this.orders = orders;
        this.stripeCheckouts = stripeCheckouts;
        this.inventory = inventory;
        this.events = events;
    }

    @Transactional
    public OnlineOrder confirmDemoPayment(String username, UUID orderId) {
        if (stripeCheckouts.existsByOrderId(orderId)) {
            throw new IllegalStateException("This order has a Stripe Checkout; demo payment is unavailable");
        }
        OnlineOrder order = orders.findByIdAndCustomerId(orderId, customers.customerId(username))
                .orElseThrow(() -> new IllegalArgumentException("Online order not found: " + orderId));
        return completeReservedOrder(order, "MOCK-CARD-" + order.getId(), "CARD", true);
    }

    @Transactional
    public StorefrontStripeCheckout prepareStripeCheckout(String username, UUID orderId,
                                                           BigDecimal rate, long eurCents) {
        var existing = stripeCheckouts.findByOrderId(orderId);
        if (existing.isPresent()) {
            requireCustomerOrder(username, orderId);
            return existing.get();
        }
        OnlineOrder order = requireCustomerOrder(username, orderId);
        // Stripe Checkout requires at least 30 minutes; retain five minutes for webhook delivery.
        order.extendPaymentDeadline(Instant.now().plus(Duration.ofMinutes(35)));
        orders.save(order);
        return stripeCheckouts.save(new StorefrontStripeCheckout(
                orderId, order.getTotalAmount().amount(), rate, eurCents));
    }

    @Transactional
    public OnlineOrder confirmStripePayment(UUID orderId, String paymentReference) {
        OnlineOrder order = orders.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Online order not found: " + orderId));
        return completeReservedOrder(order, paymentReference, "STRIPE", false);
    }

    private OnlineOrder requireCustomerOrder(String username, UUID orderId) {
        return orders.findByIdAndCustomerId(orderId, customers.customerId(username))
                .orElseThrow(() -> new IllegalArgumentException("Online order not found: " + orderId));
    }

    private OnlineOrder completeReservedOrder(OnlineOrder order, String paymentReference,
                                               String paymentMethod, boolean expireIfDue) {
        if (order.getStatus() == OnlineOrderStatus.CONFIRMED) {
            return order;
        }

        if (expireIfDue && order.expireIfDue(Instant.now())) {
            releaseReservedStock(order);
            return orders.save(order);
        }
        if (order.getStatus() != OnlineOrderStatus.PENDING_PAYMENT) {
            throw new IllegalStateException("Only unpaid pending orders can be paid");
        }

        Money costOfGoodsSold = Money.zero();
        for (OnlineOrderLine line : order.getLines()) {
            costOfGoodsSold = costOfGoodsSold.add(
                    inventory.sellReserved(line.getProductId(), line.getQuantity()));
        }

        order.confirmPayment(paymentReference);
        OnlineOrder saved = orders.save(order);
        events.publishEvent(OnlineOrderConfirmed.of(saved, paymentMethod, costOfGoodsSold));
        return saved;
    }

    private void releaseReservedStock(OnlineOrder order) {
        order.getLines().forEach(line ->
                inventory.releaseReservation(line.getProductId(), line.getQuantity()));
    }
}
