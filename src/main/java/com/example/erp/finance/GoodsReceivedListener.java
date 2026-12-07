package com.example.erp.finance;

import com.example.erp.procurement.GoodsReceived;
import com.example.erp.shared.Money;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import java.util.List;

/** Posts inventory and GRNI when goods physically arrive. */
@Component
class GoodsReceivedListener {
    private final FinanceService financeService;
    GoodsReceivedListener(FinanceService financeService) { this.financeService = financeService; }

    @ApplicationModuleListener
    void on(GoodsReceived event) {
        // Rounded once, on the order total: the same amount PurchaseOrderLookup reports, so the supplier invoice
        // clears "goods received not invoiced" exactly.
        Money total = Money.of(event.lines().stream()
                .map(line -> line.unitCost().amount().multiply(line.quantity().value()))
                .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add));
        if (total.isZero()) return;
        financeService.postIfAbsent("goods-received:" + event.purchaseOrderId(),
                "Goods received for purchase order " + event.purchaseOrderId(), event.purchaseOrderId(), List.of(
                        JournalLine.debit(AccountCode.INVENTORY, total, "Inventory received"),
                        JournalLine.credit(AccountCode.GOODS_RECEIVED_NOT_INVOICED, total, "Uninvoiced receipt")));
    }
}
