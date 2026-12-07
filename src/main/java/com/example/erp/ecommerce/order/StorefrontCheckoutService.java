package com.example.erp.ecommerce.order;

import com.example.erp.ecommerce.cart.Cart;
import com.example.erp.ecommerce.cart.CartRepository;
import com.example.erp.ecommerce.catalog.StorefrontCatalogService;

import com.example.erp.inventory.InventoryService;
import com.example.erp.shared.Money;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Converts a customer's cart into one pending order and reserves its stock atomically. */
@Service
public class StorefrontCheckoutService {

    private final StorefrontCustomerIdentity customers;
    private final CartRepository carts;
    private final OnlineOrderRepository orders;
    private final StorefrontCatalogService catalog;
    private final InventoryService inventory;
    private final Duration paymentTimeout;

    StorefrontCheckoutService(StorefrontCustomerIdentity customers,
                              CartRepository carts,
                              OnlineOrderRepository orders,
                              StorefrontCatalogService catalog,
                              InventoryService inventory,
                              @Value("${app.ecommerce.payment-timeout-minutes:15}") long paymentTimeoutMinutes) {
        this.customers = customers;
        this.carts = carts;
        this.orders = orders;
        this.catalog = catalog;
        this.inventory = inventory;
        if (paymentTimeoutMinutes < 1) {
            throw new IllegalArgumentException("E-commerce payment timeout must be at least one minute");
        }
        this.paymentTimeout = Duration.ofMinutes(paymentTimeoutMinutes);
    }

    @Transactional
    public OnlineOrder checkout(String username) {
        UUID customerId = customers.customerId(username);
        Cart cart = carts.findByCustomerId(customerId)
                .orElseThrow(() -> new IllegalStateException("Cart not found"));
        if (cart.getItems().isEmpty()) {
            throw new IllegalStateException("Cannot checkout an empty cart");
        }

        List<StorefrontCatalogService.LineQuote> quotes = cart.getItems().stream()
                .map(item -> catalog.quote(item.getProductId(), item.getQuantity())
                        .orElseThrow(() -> new IllegalArgumentException(
                                "Product is no longer available online: " + item.getProductId())))
                .toList();

        // Reservation, order creation, and cart clearing must remain one transaction.
        quotes.forEach(quote -> inventory.reserve(quote.product().id(), quote.quantity()));

        Money net = quotes.stream()
                .map(StorefrontCatalogService.LineQuote::lineTotal)
                .reduce(Money.zero(), Money::add);
        Money vat = quotes.stream()
                .map(StorefrontCatalogService.LineQuote::vatAmount)
                .reduce(Money.zero(), Money::add);
        OnlineOrder order = OnlineOrder.create(
                customerId,
                quotes.stream().map(OnlineOrderLine::from).toList(),
                net,
                vat,
                net.add(vat),
                Instant.now().plus(paymentTimeout));

        OnlineOrder saved = orders.save(order);
        cart.clear();
        carts.save(cart);
        return saved;
    }
}
