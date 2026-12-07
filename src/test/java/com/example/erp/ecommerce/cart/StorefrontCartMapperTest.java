package com.example.erp.ecommerce.cart;

import com.example.erp.ecommerce.catalog.StorefrontCatalogService;
import com.example.erp.inventory.InventoryCatalog;
import com.example.erp.shared.Money;
import com.example.erp.shared.Quantity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StorefrontCartMapperTest {
    @Test
    void cartTotalsIncludeTheSameVatAsCheckoutAndPreserveQuantities() {
        var catalog = mock(StorefrontCatalogService.class);
        var mapper = new StorefrontCartMapper(catalog);
        var productId = UUID.randomUUID();
        var quantity = Quantity.each(4);
        var cart = Cart.forCustomer(UUID.randomUUID());
        cart.addItem(productId, quantity);
        var product = new InventoryCatalog.CatalogProduct(productId, "MILK", "Milk", null,
                null, null, null, Quantity.UnitType.EACH, new BigDecimal("19"), new BigDecimal("20"));
        when(catalog.quote(productId, quantity)).thenReturn(Optional.of(
                new StorefrontCatalogService.LineQuote(product, quantity, Money.of(3),
                        Money.of(12), Money.of(new BigDecimal("2.280")))));

        var snapshot = mapper.toSnapshot(cart);

        assertThat(snapshot.items().getFirst().quantity()).isEqualTo(Quantity.each(4));
        assertThat(snapshot.subtotal()).isEqualTo(Money.of(12));
        assertThat(snapshot.vatAmount()).isEqualTo(Money.of(new BigDecimal("2.280")));
        assertThat(snapshot.totalAmount()).isEqualTo(Money.of(new BigDecimal("14.280")));
    }

    @Test
    void emptyCartHasZeroTotals() {
        var mapper = new StorefrontCartMapper(mock(StorefrontCatalogService.class));
        var snapshot = mapper.toSnapshot(Cart.forCustomer(UUID.randomUUID()));
        assertThat(snapshot.subtotal()).isEqualTo(Money.zero());
        assertThat(snapshot.vatAmount()).isEqualTo(Money.zero());
        assertThat(snapshot.totalAmount()).isEqualTo(Money.zero());
    }
}
