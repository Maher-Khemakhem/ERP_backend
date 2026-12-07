package com.example.erp.procurement;

import com.example.erp.shared.Money;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * The Procurement module's read-only contract for other modules (Finance matches supplier invoices to receipts).
 * Suppliers and purchase orders belong to Procurement: other modules never read those tables themselves.
 */
@Service
public class PurchaseOrderLookup {

    private final PurchaseOrderRepository orders;
    private final SupplierRepository suppliers;

    PurchaseOrderLookup(PurchaseOrderRepository orders, SupplierRepository suppliers) {
        this.orders = orders;
        this.suppliers = suppliers;
    }

    @Transactional(readOnly = true)
    public boolean supplierExists(UUID supplierId) {
        return supplierId != null && suppliers.existsById(supplierId);
    }

    /** The order, or empty when it does not exist. */
    @Transactional(readOnly = true)
    public Optional<PurchaseOrderInfo> findOrder(UUID orderId) {
        if (orderId == null) return Optional.empty();
        return orders.findById(orderId).map(order -> new PurchaseOrderInfo(
                order.getId(), order.getSupplierId(), order.getStatus().name(), order.totalCost()));
    }

    /**
     * A purchase order as other modules may see it.
     *
     * @param receivedValue quantity × unit cost of every line, rounded to the millime: the amount Finance booked to
     *                      "goods received not invoiced" when the goods arrived. Only meaningful once received.
     */
    public record PurchaseOrderInfo(UUID id, UUID supplierId, String status, Money receivedValue) {
        public boolean isReceived() {
            return PurchaseOrder.PurchaseOrderStatus.RECEIVED.name().equals(status);
        }
    }
}
