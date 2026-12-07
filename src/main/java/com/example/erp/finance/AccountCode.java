package com.example.erp.finance;

/** Chart-of-accounts codes used by the retail accounting MVP. */
public enum AccountCode {
    CASH_ON_HAND,
    BANK,
    CARD_CLEARING,
    INVENTORY,
    GOODS_RECEIVED_NOT_INVOICED,
    ACCOUNTS_PAYABLE,
    SALES_REVENUE,
    OUTPUT_VAT,
    INPUT_VAT,
    COST_OF_GOODS_SOLD,
    CASH_VARIANCE,
    /** Supplier invoiced more (debit) or less (credit) than the value booked when the goods were received. */
    PURCHASE_PRICE_VARIANCE,
    /** Supplier invoices for things that never went into stock (electricity, maintenance, services). */
    PURCHASE_EXPENSES
}
