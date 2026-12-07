package com.example.erp.finance;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

interface SupplierInvoiceRepository extends JpaRepository<SupplierInvoice, UUID> {
    boolean existsByInvoiceNumber(String invoiceNumber);
    List<SupplierInvoice> findAllByOrderByCreatedAtDesc();

    /** Whether the purchase order already has an invoice that is not cancelled (a receipt is invoiced once). */
    boolean existsByPurchaseOrderIdAndStatusNot(UUID purchaseOrderId, SupplierInvoice.InvoiceStatus status);

    /** Invoices linked to a purchase order, except cancelled ones. */
    List<SupplierInvoice> findByPurchaseOrderIdIsNotNullAndStatusNot(SupplierInvoice.InvoiceStatus status);
}
