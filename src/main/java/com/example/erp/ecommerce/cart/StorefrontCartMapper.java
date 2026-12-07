package com.example.erp.ecommerce.cart;

import com.example.erp.ecommerce.catalog.StorefrontCatalogService;

import com.example.erp.shared.Money;
import org.springframework.stereotype.Component;

import java.util.List;

/** Builds the priced, read-only representation returned by cart endpoints. */
@Component
class StorefrontCartMapper {

    private final StorefrontCatalogService catalogService;

    StorefrontCartMapper(StorefrontCatalogService catalogService) {
        this.catalogService = catalogService;
    }

    StorefrontCartService.CartSnapshot toSnapshot(Cart cart) {
        List<StorefrontCatalogService.LineQuote> quotes = cart.getItems().stream()
                .map(item -> catalogService.quote(item.getProductId(), item.getQuantity())
                    .orElseThrow(() -> new IllegalStateException(
                            "Cart item is no longer available online: " + item.getProductId())))
                .toList();
        List<StorefrontCartService.CartItemSnapshot> items = quotes.stream()
                .map(quote -> new StorefrontCartService.CartItemSnapshot(
                    quote.product().id(),
                    quote.product().name(),
                    quote.quantity(),
                    quote.unitPrice(),
                    quote.lineTotal(),
                    quote.product().availableQuantity(),
                    quote.product().inStock()))
                .toList();
        Money subtotal = items.stream()
                .map(StorefrontCartService.CartItemSnapshot::lineTotal)
                .reduce(Money.zero(), Money::add);
        Money vat = quotes.stream()
                .map(StorefrontCatalogService.LineQuote::vatAmount)
                .reduce(Money.zero(), Money::add);
        return new StorefrontCartService.CartSnapshot(cart.getCustomerId(), items, subtotal, vat, subtotal.add(vat));
    }
}
