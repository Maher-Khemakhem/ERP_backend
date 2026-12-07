package com.example.erp.ecommerce.order;

import com.example.erp.ecommerce.OnlineOrderConfirmed;
import com.example.erp.ecommerce.catalog.StorefrontCatalogService;
import com.example.erp.ecommerce.stripe.StorefrontStripeCheckoutRepository;
import com.example.erp.inventory.InventoryCatalog;
import com.example.erp.inventory.InventoryService;
import com.example.erp.shared.Money;
import com.example.erp.shared.Quantity;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StorefrontOrderPaymentServiceTest {

    @Test
    void demoPaymentConsumesReservationAndPublishesConfirmation() {
        StorefrontCustomerIdentity customers = mock(StorefrontCustomerIdentity.class);
        OnlineOrderRepository orders = mock(OnlineOrderRepository.class);
        StorefrontStripeCheckoutRepository checkouts = mock(StorefrontStripeCheckoutRepository.class);
        InventoryService inventory = mock(InventoryService.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        StorefrontOrderPaymentService service = new StorefrontOrderPaymentService(
                customers, orders, checkouts, inventory, events);

        UUID customerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        Quantity quantity = Quantity.each(1);
        OnlineOrder order = order(customerId, productId, quantity);

        when(customers.customerId("customer")).thenReturn(customerId);
        when(orders.findByIdAndCustomerId(order.getId(), customerId)).thenReturn(Optional.of(order));
        when(orders.save(any(OnlineOrder.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(inventory.sellReserved(productId, quantity)).thenReturn(Money.of(4));

        OnlineOrder result = service.confirmDemoPayment("customer", order.getId());

        assertThat(result.getStatus()).isEqualTo(OnlineOrderStatus.CONFIRMED);
        assertThat(result.getPaymentReference()).startsWith("MOCK-CARD-");
        verify(inventory).sellReserved(productId, quantity);
        verify(events).publishEvent(any(OnlineOrderConfirmed.class));
    }

    private static OnlineOrder order(UUID customerId, UUID productId, Quantity quantity) {
        var product = new InventoryCatalog.CatalogProduct(productId, "SKU", "Milk", null,
                null, null, null, Quantity.UnitType.EACH, new BigDecimal("19"), BigDecimal.ONE);
        var quote = new StorefrontCatalogService.LineQuote(
                product, quantity, Money.of(5), Money.of(5), Money.zero());
        return OnlineOrder.create(customerId, List.of(OnlineOrderLine.from(quote)),
                Money.of(5), Money.zero(), Money.of(5), Instant.now().plusSeconds(900));
    }
}
