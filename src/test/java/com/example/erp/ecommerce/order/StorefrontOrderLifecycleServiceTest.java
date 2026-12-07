package com.example.erp.ecommerce.order;

import com.example.erp.ecommerce.catalog.StorefrontCatalogService;
import com.example.erp.ecommerce.stripe.StorefrontStripeCheckoutQueryService;
import com.example.erp.inventory.InventoryCatalog;
import com.example.erp.inventory.InventoryService;
import com.example.erp.shared.Money;
import com.example.erp.shared.Quantity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StorefrontOrderLifecycleServiceTest {

    @Test
    void cancellationReleasesReservedStock() {
        Fixture fixture = fixture(false);

        OnlineOrder result = fixture.service.cancelPendingOrder("customer", fixture.order.getId());

        assertThat(result.getStatus()).isEqualTo(OnlineOrderStatus.CANCELLED);
        verify(fixture.inventory).releaseReservation(fixture.productId, fixture.quantity);
    }

    @Test
    void activeStripeCheckoutPreventsCancellation() {
        Fixture fixture = fixture(true);

        assertThatThrownBy(() -> fixture.service.cancelPendingOrder("customer", fixture.order.getId()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("active Stripe Checkout");
        verify(fixture.inventory, never()).releaseReservation(any(), any());
    }

    private static Fixture fixture(boolean activeStripeCheckout) {
        StorefrontCustomerIdentity customers = mock(StorefrontCustomerIdentity.class);
        OnlineOrderRepository orders = mock(OnlineOrderRepository.class);
        StorefrontStripeCheckoutQueryService checkouts = mock(StorefrontStripeCheckoutQueryService.class);
        InventoryService inventory = mock(InventoryService.class);
        StorefrontOrderLifecycleService service = new StorefrontOrderLifecycleService(
                customers, orders, checkouts, inventory);

        UUID customerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        Quantity quantity = Quantity.each(1);
        OnlineOrder order = order(customerId, productId, quantity);
        when(customers.customerId("customer")).thenReturn(customerId);
        when(orders.findByIdAndCustomerId(order.getId(), customerId)).thenReturn(Optional.of(order));
        when(orders.save(any(OnlineOrder.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(checkouts.hasActiveCheckout(order.getId())).thenReturn(activeStripeCheckout);
        return new Fixture(service, inventory, order, productId, quantity);
    }

    private static OnlineOrder order(UUID customerId, UUID productId, Quantity quantity) {
        var product = new InventoryCatalog.CatalogProduct(productId, "SKU", "Milk", null,
                null, null, null, Quantity.UnitType.EACH, new BigDecimal("19"), BigDecimal.ONE);
        var quote = new StorefrontCatalogService.LineQuote(
                product, quantity, Money.of(5), Money.of(5), Money.zero());
        return OnlineOrder.create(customerId, List.of(OnlineOrderLine.from(quote)),
                Money.of(5), Money.zero(), Money.of(5), Instant.now().plusSeconds(900));
    }

    private record Fixture(StorefrontOrderLifecycleService service, InventoryService inventory,
                           OnlineOrder order, UUID productId, Quantity quantity) {
    }
}
