package com.example.erp.ecommerce;

import com.example.erp.ecommerce.cart.StorefrontCartService;
import com.example.erp.ecommerce.order.OnlineOrder;
import com.example.erp.ecommerce.order.OnlineOrderStatus;
import com.example.erp.ecommerce.order.StorefrontCheckoutService;
import com.example.erp.ecommerce.order.StorefrontOrderLifecycleService;
import com.example.erp.ecommerce.order.StorefrontOrderPaymentService;
import com.example.erp.ecommerce.order.StorefrontOrderQueryService;
import com.example.erp.ecommerce.stripe.StorefrontStripeCheckout;
import com.example.erp.ecommerce.stripe.StorefrontStripeCheckoutQueryService;
import com.example.erp.shared.Money;
import com.example.erp.shared.Quantity;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Compatibility facade for callers that used the original all-in-one service.
 * New application code should depend on the focused services directly.
 */
@Deprecated(forRemoval = false)
@Service
public class StorefrontOrderService {

    private final StorefrontCartService carts;
    private final StorefrontCheckoutService checkout;
    private final StorefrontOrderPaymentService payments;
    private final StorefrontOrderQueryService queries;
    private final StorefrontOrderLifecycleService lifecycle;
    private final StorefrontStripeCheckoutQueryService stripeQueries;

    StorefrontOrderService(StorefrontCartService carts,
                           StorefrontCheckoutService checkout,
                           StorefrontOrderPaymentService payments,
                           StorefrontOrderQueryService queries,
                           StorefrontOrderLifecycleService lifecycle,
                           StorefrontStripeCheckoutQueryService stripeQueries) {
        this.carts = carts;
        this.checkout = checkout;
        this.payments = payments;
        this.queries = queries;
        this.lifecycle = lifecycle;
        this.stripeQueries = stripeQueries;
    }

    public CartSnapshot getCart(String username) {
        return CartSnapshot.from(carts.getCart(username));
    }

    public CartSnapshot addItem(String username, UUID productId, Quantity quantity) {
        return CartSnapshot.from(carts.addItem(username, productId, quantity));
    }

    public CartSnapshot changeItemQuantity(String username, UUID productId, Quantity quantity) {
        return CartSnapshot.from(carts.changeItemQuantity(username, productId, quantity));
    }

    public CartSnapshot removeItem(String username, UUID productId) {
        return CartSnapshot.from(carts.removeItem(username, productId));
    }

    public OnlineOrder checkout(String username) {
        return checkout.checkout(username);
    }

    public OnlineOrder confirmPayment(String username, UUID orderId) {
        return payments.confirmDemoPayment(username, orderId);
    }

    public StorefrontStripeCheckout prepareStripeCheckout(String username, UUID orderId,
                                                           BigDecimal rate, long eurCents) {
        return payments.prepareStripeCheckout(username, orderId, rate, eurCents);
    }

    public OnlineOrder confirmStripePayment(UUID orderId, String paymentReference) {
        return payments.confirmStripePayment(orderId, paymentReference);
    }

    public List<OnlineOrder> listOrders(String username) {
        return queries.listOrders(username);
    }

    public Map<UUID, String> stripeStatuses(List<OnlineOrder> orders) {
        return stripeQueries.statusesFor(orders);
    }

    public String stripeStatus(UUID orderId) {
        return stripeQueries.statusFor(orderId);
    }

    public OnlineOrder getOrder(String username, UUID orderId) {
        return queries.getOrder(username, orderId);
    }

    public List<OnlineOrder> listAllOrders() {
        return queries.listAllOrders();
    }

    public OnlineOrder getOrderForStaff(UUID orderId) {
        return queries.getOrderForStaff(orderId);
    }

    public OnlineOrder cancelPendingOrder(String username, UUID orderId) {
        return lifecycle.cancelPendingOrder(username, orderId);
    }

    public OnlineOrder cancelPendingOrderForStaff(UUID orderId) {
        return lifecycle.cancelPendingOrderForStaff(orderId);
    }

    public List<UUID> findDueOrderIds(Instant deadline) {
        return lifecycle.findDueOrderIds(deadline);
    }

    public boolean expirePendingOrder(UUID orderId) {
        return lifecycle.expirePendingOrder(orderId);
    }

    public OnlineOrder advanceFulfillment(UUID orderId, OnlineOrderStatus nextStatus) {
        return lifecycle.advanceFulfillment(orderId, nextStatus);
    }

    public OnlineOrder completePickup(UUID orderId, String code, String staffUsername) {
        return lifecycle.completePickup(orderId, code, staffUsername);
    }

    public record CartSnapshot(UUID customerId, List<CartItemSnapshot> items, Money subtotal) {
        private static CartSnapshot from(StorefrontCartService.CartSnapshot cart) {
            return new CartSnapshot(
                    cart.customerId(),
                    cart.items().stream().map(CartItemSnapshot::from).toList(),
                    cart.subtotal());
        }
    }

    public record CartItemSnapshot(UUID productId, String productName, Quantity quantity,
                                   Money unitPrice, Money lineTotal,
                                   BigDecimal availableQuantity, boolean inStock) {
        private static CartItemSnapshot from(StorefrontCartService.CartItemSnapshot item) {
            return new CartItemSnapshot(item.productId(), item.productName(), item.quantity(),
                    item.unitPrice(), item.lineTotal(), item.availableQuantity(), item.inStock());
        }
    }
}
