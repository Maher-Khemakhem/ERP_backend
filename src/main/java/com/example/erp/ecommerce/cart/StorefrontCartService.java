package com.example.erp.ecommerce.cart;

import com.example.erp.ecommerce.order.StorefrontCustomerIdentity;
import com.example.erp.shared.Money;
import com.example.erp.shared.Quantity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Owns storefront cart commands and cart retrieval. */
@Service
public class StorefrontCartService {

    private final StorefrontCustomerIdentity customers;
    private final CartRepository carts;
    private final StorefrontCartMapper mapper;

    StorefrontCartService(StorefrontCustomerIdentity customers,
                          CartRepository carts,
                          StorefrontCartMapper mapper) {
        this.customers = customers;
        this.carts = carts;
        this.mapper = mapper;
    }

    @Transactional
    public CartSnapshot getCart(String username) {
        UUID customerId = customers.customerId(username);
        Cart cart = carts.findByCustomerId(customerId)
                .orElseGet(() -> carts.save(Cart.forCustomer(customerId)));
        return mapper.toSnapshot(cart);
    }

    @Transactional
    public CartSnapshot addItem(String username, UUID productId, Quantity quantity) {
        requirePositive(quantity);
        UUID customerId = customers.customerId(username);
        Cart cart = carts.findByCustomerId(customerId)
                .orElseGet(() -> Cart.forCustomer(customerId));
        cart.addItem(productId, quantity);
        carts.save(cart);
        return mapper.toSnapshot(cart);
    }

    @Transactional
    public CartSnapshot changeItemQuantity(String username, UUID productId, Quantity quantity) {
        requirePositive(quantity);
        Cart cart = requireCart(customers.customerId(username));
        cart.replaceItem(productId, quantity);
        carts.save(cart);
        return mapper.toSnapshot(cart);
    }

    @Transactional
    public CartSnapshot removeItem(String username, UUID productId) {
        Cart cart = requireCart(customers.customerId(username));
        cart.removeItem(productId);
        carts.save(cart);
        return mapper.toSnapshot(cart);
    }

    private Cart requireCart(UUID customerId) {
        return carts.findByCustomerId(customerId)
                .orElseThrow(() -> new IllegalStateException("Cart not found"));
    }

    private static void requirePositive(Quantity quantity) {
        if (quantity == null || quantity.isZero()) {
            throw new IllegalArgumentException("Quantity must be greater than zero");
        }
    }

    public record CartSnapshot(UUID customerId, List<CartItemSnapshot> items, Money subtotal,
                               Money vatAmount, Money totalAmount) {
    }

    public record CartItemSnapshot(UUID productId, String productName, Quantity quantity,
                                   Money unitPrice, Money lineTotal,
                                   BigDecimal availableQuantity, boolean inStock) {
    }
}
