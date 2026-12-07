-- Brings the PostgreSQL schema in line with the .NET backend (its migrations 0002, 0004, 0005 and 0006).

-- 1. Supplier invoices are matched to goods receipts: the difference is a purchase price variance, and an invoice
--    that is not linked to a receipt (electricity, services...) is a purchase expense.
ALTER TABLE finance.journal_line DROP CONSTRAINT IF EXISTS journal_line_account_code_check;
ALTER TABLE finance.journal_line ADD CONSTRAINT journal_line_account_code_check CHECK (account_code IN (
    'CASH_ON_HAND', 'BANK', 'CARD_CLEARING', 'INVENTORY',
    'GOODS_RECEIVED_NOT_INVOICED', 'ACCOUNTS_PAYABLE', 'SALES_REVENUE',
    'OUTPUT_VAT', 'INPUT_VAT', 'COST_OF_GOODS_SOLD', 'CASH_VARIANCE',
    'PURCHASE_PRICE_VARIANCE', 'PURCHASE_EXPENSES'
));

-- 2. A goods receipt (purchase order) is invoiced once. The API checks it before saving; this index makes the rule
--    hold when two people record an invoice for the same order at the same moment. Invoices without an order and
--    cancelled invoices are not counted, so a cancelled invoice can be replaced.
CREATE UNIQUE INDEX IF NOT EXISTS ux_supplier_invoice_purchase_order
    ON finance.supplier_invoice (purchase_order_id)
    WHERE purchase_order_id IS NOT NULL AND status IN ('OPEN', 'PARTIALLY_PAID', 'PAID');

-- 3. At most one open (unacknowledged) low-stock alert per product. Existing duplicates are kept but acknowledged,
--    except the oldest open alert of each product.
WITH ranked AS (
    SELECT id, ROW_NUMBER() OVER (PARTITION BY product_id ORDER BY raised_at, id) AS position
    FROM procurement.low_stock_alert
    WHERE NOT acknowledged
)
UPDATE procurement.low_stock_alert alert
SET acknowledged = TRUE
FROM ranked
WHERE ranked.id = alert.id AND ranked.position > 1;

CREATE UNIQUE INDEX IF NOT EXISTS ux_low_stock_alert_open_product
    ON procurement.low_stock_alert (product_id)
    WHERE NOT acknowledged;

-- 4. The Tunisian dinar has three decimals (millimes) and weights are kept to the gram, but these columns, created
--    by Hibernate, kept only two: every value was rounded (1.655 TND became 1.66, 0.755 kg became 0.76 kg).
--    Widening the scale never changes a stored value.
ALTER TABLE inventory.lot_entry ALTER COLUMN on_hand_value TYPE NUMERIC(19, 3);
ALTER TABLE inventory.lot_entry ALTER COLUMN reserved_value TYPE NUMERIC(19, 3);
ALTER TABLE pricing.product_price ALTER COLUMN unit_price TYPE NUMERIC(19, 3);
ALTER TABLE procurement.purchase_order_line ALTER COLUMN value TYPE NUMERIC(19, 3);
ALTER TABLE procurement.purchase_order_line ALTER COLUMN unit_cost TYPE NUMERIC(19, 3);
ALTER TABLE pos.transaction_line ALTER COLUMN value TYPE NUMERIC(19, 3);
ALTER TABLE pos.transaction_line ALTER COLUMN line_total TYPE NUMERIC(19, 3);
ALTER TABLE pos.cash_session ALTER COLUMN opening_float TYPE NUMERIC(19, 3);
ALTER TABLE pos.cash_session ALTER COLUMN expected_cash TYPE NUMERIC(19, 3);
ALTER TABLE pos.cash_session ALTER COLUMN counted_cash TYPE NUMERIC(19, 3);
ALTER TABLE finance.ledger_entry ALTER COLUMN amount TYPE NUMERIC(19, 3);

-- 5. Placing a purchase order e-mails it to the supplier in the background. These columns record each request and
--    its outcome so the ERP can show "sent to x on ...", "not sent: reason" or "sending...", and so a retried event
--    never sends the same request twice.
--      supplier_email_requested_at  when the order was placed or the e-mail was last re-sent (NULL: never requested)
--      supplier_emailed_at          when the last request was delivered to the mail server
--      supplier_email_to            the address it was sent to
--      supplier_email_error         why the last request was not sent (NULL when sent or still pending)
ALTER TABLE procurement.purchase_order
    ADD COLUMN IF NOT EXISTS supplier_email_requested_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS supplier_emailed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS supplier_email_to VARCHAR(255),
    ADD COLUMN IF NOT EXISTS supplier_email_error VARCHAR(500);
