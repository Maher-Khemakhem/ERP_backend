package com.example.erp.ecommerce.order;

import com.example.erp.ecommerce.cart.StorefrontCartService;
import com.example.erp.ecommerce.stripe.StorefrontStripeCheckoutQueryService;

import com.example.erp.shared.Quantity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/store")
public class StorefrontOrderController {

    private final StorefrontCartService carts;
    private final StorefrontCheckoutService checkout;
    private final StorefrontOrderPaymentService payments;
    private final StorefrontOrderQueryService orders;
    private final StorefrontOrderLifecycleService lifecycle;
    private final StorefrontStripeCheckoutQueryService stripeCheckouts;

    StorefrontOrderController(StorefrontCartService carts,
                              StorefrontCheckoutService checkout,
                              StorefrontOrderPaymentService payments,
                              StorefrontOrderQueryService orders,
                              StorefrontOrderLifecycleService lifecycle,
                              StorefrontStripeCheckoutQueryService stripeCheckouts) {
        this.carts = carts;
        this.checkout = checkout;
        this.payments = payments;
        this.orders = orders;
        this.lifecycle = lifecycle;
        this.stripeCheckouts = stripeCheckouts;
    }

    public record QuantityRequest(
            @NotNull UUID productId,
            @NotNull @Positive BigDecimal quantityValue,
            @NotNull String unitType) {
    }

    public record CartItemView(UUID productId, String productName, String quantity,
                               String unitType, String unitPrice, String lineTotal,
                               BigDecimal availableQuantity, boolean inStock) {
        static CartItemView from(StorefrontCartService.CartItemSnapshot item) {
            return new CartItemView(
                    item.productId(),
                    item.productName(),
                    item.quantity().toString(),
                    item.quantity().unitType().name(),
                    item.unitPrice().toString(),
                    item.lineTotal().toString(),
                    item.availableQuantity(),
                    item.inStock());
        }
    }

    public record CartView(List<CartItemView> items, String subtotal, String vatAmount, String totalAmount) {
        static CartView from(StorefrontCartService.CartSnapshot cart) {
            return new CartView(
                    cart.items().stream().map(CartItemView::from).toList(),
                    cart.subtotal().toString(),
                    cart.vatAmount().toString(),
                    cart.totalAmount().toString());
        }
    }

    public record OrderLineView(UUID productId, String productName, String quantity,
                                String unitType, String unitPrice, String lineTotal,
                                String vatAmount) {
        static OrderLineView from(OnlineOrderLine line) {
            return new OrderLineView(
                    line.getProductId(),
                    line.getProductName(),
                    line.getQuantity().toString(),
                    line.getQuantity().unitType().name(),
                    line.getUnitPrice().toString(),
                    line.getLineTotal().toString(),
                    line.getVatAmount().toString());
        }
    }

    public record OrderView(UUID id, String orderNumber, String status, String netAmount,
                            String vatAmount, String totalAmount, String paymentReference,
                            String createdAt, String confirmedAt, String expiresAt,
                            String cancelledAt, String expiredAt, String stripeStatus,
                            String pickupCode,
                            List<OrderLineView> lines) {
        static OrderView from(OnlineOrder order, String stripeStatus) {
            return new OrderView(
                    order.getId(),
                    order.getOrderNumber(),
                    order.getStatus().name(),
                    order.getNetAmount().toString(),
                    order.getVatAmount().toString(),
                    order.getTotalAmount().toString(),
                    order.getPaymentReference(),
                    order.getCreatedAt().toString(),
                    order.getConfirmedAt() == null ? null : order.getConfirmedAt().toString(),
                    order.getExpiresAt().toString(),
                    order.getCancelledAt() == null ? null : order.getCancelledAt().toString(),
                    order.getExpiredAt() == null ? null : order.getExpiredAt().toString(),
                    stripeStatus,
                    order.getPickupCode() == null ? null : order.getPickupCode().substring(0, 6)
                            + "-" + order.getPickupCode().substring(6),
                    order.getLines().stream().map(OrderLineView::from).toList());
        }

        static OrderView from(OnlineOrder order) { return from(order, null); }
    }

    @GetMapping("/cart")
    public CartView cart(Authentication authentication) {
        return CartView.from(carts.getCart(authentication.getName()));
    }

    @PostMapping("/cart/items")
    public CartView addItem(Authentication authentication,
                            @Valid @RequestBody QuantityRequest request) {
        return CartView.from(carts.addItem(
                authentication.getName(), request.productId(), parseQuantity(request.quantityValue(), request.unitType())));
    }

    @PutMapping("/cart/items/{productId}")
    public CartView changeItem(Authentication authentication,
                               @PathVariable UUID productId,
                               @Valid @RequestBody QuantityRequest request) {
        if (!productId.equals(request.productId())) {
            throw new IllegalArgumentException("Product ID in path and body must match");
        }
        return CartView.from(carts.changeItemQuantity(
                authentication.getName(), productId, parseQuantity(request.quantityValue(), request.unitType())));
    }

    @DeleteMapping("/cart/items/{productId}")
    public CartView removeItem(Authentication authentication, @PathVariable UUID productId) {
        return CartView.from(carts.removeItem(authentication.getName(), productId));
    }

    @PostMapping("/checkout")
    public ResponseEntity<OrderView> checkout(Authentication authentication) {
        return ResponseEntity.status(201)
                .body(OrderView.from(checkout.checkout(authentication.getName())));
    }

    @PostMapping("/checkout/{orderId}/confirm-payment")
    public OrderView confirmPayment(Authentication authentication, @PathVariable UUID orderId) {
        return OrderView.from(payments.confirmDemoPayment(authentication.getName(), orderId));
    }

    @GetMapping("/orders")
    public List<OrderView> orders(Authentication authentication) {
        var customerOrders = orders.listOrders(authentication.getName());
        var statuses = stripeCheckouts.statusesFor(customerOrders);
        return customerOrders.stream().map(order -> OrderView.from(order, statuses.get(order.getId()))).toList();
    }

    @GetMapping("/orders/{orderId}")
    public OrderView order(Authentication authentication, @PathVariable UUID orderId) {
        return OrderView.from(orders.getOrder(authentication.getName(), orderId),
                stripeCheckouts.statusFor(orderId));
    }

    @PostMapping("/orders/{orderId}/cancel")
    public OrderView cancelOrder(Authentication authentication, @PathVariable UUID orderId) {
        return OrderView.from(lifecycle.cancelPendingOrder(authentication.getName(), orderId),
                stripeCheckouts.statusFor(orderId));
    }

    private static Quantity parseQuantity(BigDecimal value, String unitType) {
        Quantity.UnitType type;
        try {
            type = Quantity.UnitType.valueOf(unitType.trim().toUpperCase());
        } catch (Exception ex) {
            throw new IllegalArgumentException("Unknown quantity unit type: " + unitType);
        }
        if (type == Quantity.UnitType.EACH) {
            try {
                return Quantity.each(value.intValueExact());
            } catch (ArithmeticException ex) {
                throw new IllegalArgumentException("EACH quantity must be a whole number", ex);
            }
        }
        return new Quantity(value, type);
    }
}
