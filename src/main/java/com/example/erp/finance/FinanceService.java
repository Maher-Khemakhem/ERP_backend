package com.example.erp.finance;

import com.example.erp.procurement.PurchaseOrderLookup;
import com.example.erp.shared.Money;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
class FinanceService {
    private final JournalEntryRepository journalRepository;
    private final SupplierInvoiceRepository invoiceRepository;
    private final SupplierPaymentRepository paymentRepository;
    private final PurchaseOrderLookup procurement;

    FinanceService(JournalEntryRepository journalRepository, SupplierInvoiceRepository invoiceRepository,
                   SupplierPaymentRepository paymentRepository, PurchaseOrderLookup procurement) {
        this.journalRepository = journalRepository;
        this.invoiceRepository = invoiceRepository;
        this.paymentRepository = paymentRepository;
        this.procurement = procurement;
    }

    @Transactional
    JournalEntry postIfAbsent(String eventKey, String description, UUID referenceId, List<JournalLine> lines) {
        return journalRepository.findByEventKey(eventKey)
                .orElseGet(() -> journalRepository.save(JournalEntry.post(eventKey, description, referenceId, lines)));
    }

    @Transactional
    void postSale(String eventKey, String description, UUID referenceId, String paymentMethod,
                  Money netAmount, Money vatAmount, Money grossAmount, Money costOfGoodsSold) {
        AccountCode paymentAccount = "CASH".equalsIgnoreCase(paymentMethod)
                ? AccountCode.CASH_ON_HAND : AccountCode.CARD_CLEARING;
        List<JournalLine> lines = new ArrayList<>();
        lines.add(JournalLine.debit(paymentAccount, grossAmount, "Customer payment"));
        lines.add(JournalLine.credit(AccountCode.SALES_REVENUE, netAmount, "Retail sale"));
        if (!vatAmount.isZero()) lines.add(JournalLine.credit(AccountCode.OUTPUT_VAT, vatAmount, "Output VAT"));
        if (!costOfGoodsSold.isZero()) {
            lines.add(JournalLine.debit(AccountCode.COST_OF_GOODS_SOLD, costOfGoodsSold, "Cost of goods sold"));
            lines.add(JournalLine.credit(AccountCode.INVENTORY, costOfGoodsSold, "Inventory consumed"));
        }
        postIfAbsent(eventKey, description, referenceId, lines);
    }

    /**
     * Records a supplier invoice. The supplier must exist; a linked purchase order must belong to that supplier, have
     * been received and not be invoiced yet (one invoice per receipt; the database enforces it too).
     */
    @Transactional
    SupplierInvoice createInvoice(UUID supplierId, UUID purchaseOrderId, String invoiceNumber,
                                  Money subtotal, BigDecimal vatRate, LocalDate issueDate, LocalDate dueDate) {
        if (vatRate.signum() < 0 || vatRate.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("VAT rate must be between 0 and 100");
        }
        if (!subtotal.isGreaterThan(Money.zero())) {
            throw new IllegalArgumentException("Invoice subtotal must be positive");
        }
        if (!procurement.supplierExists(supplierId)) {
            throw new IllegalArgumentException("Supplier not found: " + supplierId);
        }
        Money receivedValue = null;
        if (purchaseOrderId != null) {
            PurchaseOrderLookup.PurchaseOrderInfo order = procurement.findOrder(purchaseOrderId)
                    .orElseThrow(() -> new IllegalArgumentException("Purchase order not found: " + purchaseOrderId));
            if (!order.supplierId().equals(supplierId)) {
                throw new IllegalArgumentException("The purchase order belongs to another supplier.");
            }
            if (!order.isReceived()) {
                throw new IllegalStateException("Only a received purchase order can be invoiced.");
            }
            if (invoiceRepository.existsByPurchaseOrderIdAndStatusNot(purchaseOrderId, SupplierInvoice.InvoiceStatus.CANCELLED)) {
                throw new IllegalStateException("This purchase order has already been invoiced.");
            }
            receivedValue = order.receivedValue();
        }
        if (invoiceRepository.existsByInvoiceNumber(invoiceNumber.trim())) {
            throw new IllegalArgumentException("Invoice number already exists: " + invoiceNumber);
        }
        Money tax = subtotal.multiply(vatRate.divide(BigDecimal.valueOf(100), 8, java.math.RoundingMode.HALF_UP));
        Money total = subtotal.add(tax);
        SupplierInvoice invoice = SupplierInvoice.create(supplierId, purchaseOrderId, invoiceNumber,
                subtotal, tax, total, issueDate, dueDate);
        invoiceRepository.saveAndFlush(invoice);
        postIfAbsent("supplier-invoice:" + invoice.getId(), "Supplier invoice " + invoice.getInvoiceNumber(),
                invoice.getId(), invoice.postingLines(receivedValue));
        return invoice;
    }

    /** Where each purchase order stands in Finance: its invoice, the invoice status and what is still owed. */
    @Transactional(readOnly = true)
    List<SupplierInvoice> orderInvoices() {
        return invoiceRepository.findByPurchaseOrderIdIsNotNullAndStatusNot(SupplierInvoice.InvoiceStatus.CANCELLED);
    }

    @Transactional
    SupplierInvoice payInvoice(UUID invoiceId, String paymentReference, Money amount,
                               String paymentMethod, LocalDate paidDate) {
        var existingPayment = paymentRepository.findByPaymentReference(paymentReference);
        if (existingPayment.isPresent()) {
            if (!existingPayment.get().getInvoiceId().equals(invoiceId)) {
                throw new IllegalArgumentException("Payment reference already belongs to another invoice");
            }
            return invoiceRepository.findById(invoiceId).orElseThrow();
        }
        SupplierInvoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Supplier invoice not found: " + invoiceId));
        SupplierPayment payment = SupplierPayment.create(paymentReference, invoiceId, amount, paymentMethod, paidDate);
        invoice.recordPayment(amount);
        paymentRepository.save(payment);
        // A transfer and a cheque leave the bank account; cash is handed over from the store's cash on hand.
        AccountCode source = payment.isCash() ? AccountCode.CASH_ON_HAND : AccountCode.BANK;
        postIfAbsent("supplier-payment:" + paymentReference, "Payment for supplier invoice " + invoice.getInvoiceNumber(),
                invoiceId, List.of(JournalLine.debit(AccountCode.ACCOUNTS_PAYABLE, amount, "Reduce supplier payable"),
                        JournalLine.credit(source, amount, "Supplier payment")));
        return invoiceRepository.save(invoice);
    }

    @Transactional
    void settleCard(String settlementReference, Money amount, LocalDate settlementDate) {
        postIfAbsent("card-settlement:" + settlementReference, "Card settlement " + settlementReference, null,
                List.of(JournalLine.debit(AccountCode.BANK, amount, "Card settlement received"),
                        JournalLine.credit(AccountCode.CARD_CLEARING, amount, "Clear card receivable")));
    }

}
