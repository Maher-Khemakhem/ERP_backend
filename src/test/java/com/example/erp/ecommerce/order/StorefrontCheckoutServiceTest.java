package com.example.erp.ecommerce.order;

import com.example.erp.ecommerce.cart.Cart;
import com.example.erp.ecommerce.cart.CartRepository;
import com.example.erp.ecommerce.catalog.StorefrontCatalogService;
import com.example.erp.inventory.InventoryCatalog;
import com.example.erp.inventory.InventoryService;
import com.example.erp.shared.Money;
import com.example.erp.shared.Quantity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StorefrontCheckoutServiceTest {

    @Test
    void checkoutReservesStockCreatesOrderAndClearsCart() {
        StorefrontCustomerIdentity customers = mock(StorefrontCustomerIdentity.class);
        CartRepository carts = mock(CartRepository.class);
        OnlineOrderRepository orders = mock(OnlineOrderRepository.class);
        StorefrontCatalogService catalog = mock(StorefrontCatalogService.class);
        InventoryService inventory = mock(InventoryService.class);
        StorefrontCheckoutService service = new StorefrontCheckoutService(
                customers, carts, orders, catalog, inventory, 15);

        UUID customerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        Quantity quantity = Quantity.each(2);
        Cart cart = Cart.forCustomer(customerId);
        cart.addItem(productId, quantity);
        var product = new InventoryCatalog.CatalogProduct(productId, "SKU", "Milk", null,
                null, null, null, Quantity.UnitType.EACH, new BigDecimal("19"), new BigDecimal("5"));
        var quote = new StorefrontCatalogService.LineQuote(
                product, quantity, Money.of(3), Money.of(6), Money.of(new BigDecimal("1.140")));

        when(customers.customerId("customer")).thenReturn(customerId);
        when(carts.findByCustomerId(customerId)).thenReturn(Optional.of(cart));
        when(catalog.quote(productId, quantity)).thenReturn(Optional.of(quote));
        when(orders.save(any(OnlineOrder.class))).thenAnswer(invocation -> invocation.getArgument(0));

        OnlineOrder result = service.checkout("customer");

        verify(inventory).reserve(productId, quantity);
        verify(orders).save(result);
        verify(carts).save(cart);
        assertThat(cart.getItems()).isEmpty();
        assertThat(result.getTotalAmount()).isEqualTo(Money.of(new BigDecimal("7.140")));
    }
}
