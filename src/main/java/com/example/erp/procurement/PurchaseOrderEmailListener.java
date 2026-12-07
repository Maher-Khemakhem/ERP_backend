package com.example.erp.procurement;

import com.example.erp.inventory.InventoryService;
import com.example.erp.inventory.Product;
import com.example.erp.shared.EmailSender;
import com.example.erp.shared.EmailSender.EmailMessage;
import com.example.erp.shared.Money;
import com.example.erp.shared.Quantity;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Collator;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * E-mails a placed purchase order to its supplier. Runs in the background after the order is committed, so placing
 * an order never waits for (or fails because of) the mail server.
 *
 * <p>Every outcome is recorded on the order and shown in the ERP: sent (to whom, when) or not sent (why: no address,
 * mail not configured, server unreachable...). A failure is not retried automatically; the user fixes the cause and
 * clicks "Renvoyer". Idempotence: an event only sends if its request is still the order's latest unanswered one. The
 * one gap is a crash between the SMTP send and the commit, which can send the mail twice.
 */
@Component
class PurchaseOrderEmailListener {

    private static final Logger log = LoggerFactory.getLogger(PurchaseOrderEmailListener.class);
    private static final Locale FRENCH = Locale.FRANCE;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy", FRENCH);

    private final PurchaseOrderRepository orders;
    private final SupplierRepository suppliers;
    private final InventoryService inventory;
    private final EmailSender email;

    PurchaseOrderEmailListener(PurchaseOrderRepository orders, SupplierRepository suppliers,
                               InventoryService inventory, EmailSender email) {
        this.orders = orders;
        this.suppliers = suppliers;
        this.inventory = inventory;
        this.email = email;
    }

    @ApplicationModuleListener
    void on(PurchaseOrderEmailRequested event) {
        PurchaseOrder order = orders.findById(event.purchaseOrderId()).orElse(null);
        if (order == null || !order.awaitsSupplierEmail(event.requestedAt())) return;
        handle(order);
        orders.save(order);
    }

    private void handle(PurchaseOrder order) {
        if (order.getStatus() == PurchaseOrder.PurchaseOrderStatus.CANCELLED) {
            order.recordSupplierEmailNotSent(null, "La commande a été annulée avant l'envoi.");
            return;
        }
        Supplier supplier = suppliers.findById(order.getSupplierId()).orElse(null);
        if (supplier == null) {
            order.recordSupplierEmailNotSent(null, "Fournisseur introuvable.");
            return;
        }
        String to = supplier.getContactEmail() == null ? "" : supplier.getContactEmail().trim();
        if (to.isEmpty()) {
            order.recordSupplierEmailNotSent(null, "Le fournisseur n'a pas d'adresse e-mail.");
            return;
        }
        if (!isValidAddress(to)) {
            order.recordSupplierEmailNotSent(to, "Adresse e-mail du fournisseur invalide : " + to);
            return;
        }
        if (!email.isConfigured()) {
            order.recordSupplierEmailNotSent(to,
                    "L'envoi d'e-mails n'est pas configuré sur le serveur (SMTP_HOST).");
            return;
        }
        try {
            email.send(compose(order, supplier, to));
        } catch (MailException | IllegalStateException ex) {
            log.warn("Purchase order {} could not be e-mailed to {}", order.getId(), to, ex);
            order.recordSupplierEmailNotSent(to,
                    "Le serveur d'e-mail a refusé ou n'a pas pu envoyer le message : " + ex.getMessage());
            return;
        }
        order.recordSupplierEmailSent(to, Instant.now());
        log.info("Purchase order {} e-mailed to {}", order.getId(), to);
    }

    /** The order number shown everywhere in the ERP: the first 8 characters of its id. */
    static String orderNumber(UUID id) {
        return id.toString().replace("-", "").substring(0, 8).toUpperCase(Locale.ROOT);
    }

    private record Line(String name, String sku, String quantity, String unitCost, String total) {
    }

    EmailMessage compose(PurchaseOrder order, Supplier supplier, String to) {
        String number = orderNumber(order.getId());
        Instant requested = order.getSupplierEmailRequestedAt() == null ? Instant.now() : order.getSupplierEmailRequestedAt();
        String date = DATE.format(requested.atZone(ZoneId.systemDefault()));
        Collator collator = Collator.getInstance(FRENCH);
        collator.setStrength(Collator.SECONDARY);
        List<Line> lines = order.getLines().stream().map(line -> {
            Product product = inventory.findProductById(line.getProductId()).orElse(null);
            boolean each = line.getQuantity().unitType() == Quantity.UnitType.EACH;
            BigDecimal quantity = line.getQuantity().value();
            return new Line(
                    product == null ? "Produit " + line.getProductId().toString().substring(0, 8) : product.getName(),
                    product == null ? "" : product.getSku(),
                    each ? quantity.setScale(0, RoundingMode.HALF_UP).toPlainString() : decimal(quantity) + " kg",
                    money(line.getUnitCost()),
                    money(Money.of(line.getUnitCost().amount().multiply(quantity))));
        }).sorted(Comparator.comparing(Line::name, collator)).toList();
        String total = money(order.totalCost());
        String subject = "Bon de commande #" + number + " du " + date;

        StringBuilder text = new StringBuilder()
                .append("Bonjour ").append(supplier.getName()).append(",\n\n")
                .append("Veuillez trouver ci-dessous notre bon de commande #").append(number)
                .append(" du ").append(date).append(".\n\n");
        for (Line line : lines) {
            text.append("- ").append(line.name())
                    .append(line.sku().isEmpty() ? "" : " (réf. " + line.sku() + ")")
                    .append(" : ").append(line.quantity()).append(" x ").append(line.unitCost())
                    .append(" HT = ").append(line.total()).append(" HT\n");
        }
        text.append("\nTotal HT : ").append(total).append("\n\n")
                .append("Merci de nous confirmer la date de livraison en répondant à ce message.\n")
                .append("Lors de la livraison, merci de rappeler le numéro de commande sur le bon de livraison.\n\n")
                .append("Cordialement,\nLe service achats\n");

        StringBuilder rows = new StringBuilder();
        String cell = "padding:8px;border-bottom:1px solid #e5e7eb";
        String number_ = cell + ";text-align:right;white-space:nowrap";
        for (Line line : lines) {
            rows.append("<tr>")
                    .append("<td style=\"").append(cell).append("\">").append(h(line.name()))
                    .append("<br><span style=\"color:#6b7280;font-size:12px\">").append(h(line.sku())).append("</span></td>")
                    .append("<td style=\"").append(number_).append("\">").append(h(line.quantity())).append("</td>")
                    .append("<td style=\"").append(number_).append("\">").append(h(line.unitCost())).append("</td>")
                    .append("<td style=\"").append(number_).append("\">").append(h(line.total())).append("</td>")
                    .append("</tr>");
        }
        String html = """
                <!DOCTYPE html>
                <html lang="fr"><body style="margin:0;padding:24px;background:#f3f4f6;font-family:Segoe UI,Arial,sans-serif;color:#111827">
                  <div style="max-width:640px;margin:0 auto;background:#ffffff;border-radius:8px;padding:24px">
                    <h1 style="margin:0 0 4px;font-size:20px">Bon de commande #%1$s</h1>
                    <p style="margin:0 0 20px;color:#6b7280">Du %2$s · Fournisseur : %3$s</p>
                    <p>Bonjour %3$s,</p>
                    <p>Veuillez trouver ci-dessous notre commande. Merci de nous confirmer la date de livraison en répondant à ce message.</p>
                    <table style="width:100%%;border-collapse:collapse;font-size:14px;margin:16px 0">
                      <thead>
                        <tr style="background:#f9fafb;text-align:left">
                          <th style="padding:8px">Produit</th>
                          <th style="padding:8px;text-align:right">Quantité</th>
                          <th style="padding:8px;text-align:right">Prix unitaire HT</th>
                          <th style="padding:8px;text-align:right">Total HT</th>
                        </tr>
                      </thead>
                      <tbody>%4$s</tbody>
                      <tfoot>
                        <tr><td colspan="3" style="padding:12px 8px;text-align:right;font-weight:600">Total HT</td>
                            <td style="padding:12px 8px;text-align:right;font-weight:600;white-space:nowrap">%5$s</td></tr>
                      </tfoot>
                    </table>
                    <p style="color:#6b7280;font-size:13px">Merci de rappeler le numéro de commande #%1$s sur le bon de livraison.</p>
                    <p>Cordialement,<br>Le service achats</p>
                  </div>
                </body></html>
                """.formatted(number, date, h(supplier.getName()), rows, h(total));
        return new EmailMessage(to, subject, text.toString(), html);
    }

    private static boolean isValidAddress(String address) {
        try {
            new InternetAddress(address, true);
            return address.contains("@");
        } catch (AddressException ex) {
            return false;
        }
    }

    private static String decimal(BigDecimal value) {
        DecimalFormat format = new DecimalFormat("0.000", DecimalFormatSymbols.getInstance(FRENCH));
        return format.format(value);
    }

    private static String money(Money value) {
        DecimalFormat format = new DecimalFormat("#,##0.000", DecimalFormatSymbols.getInstance(FRENCH));
        return format.format(value.amount()) + " TND";
    }

    private static String h(String value) {
        return HtmlUtils.htmlEscape(value == null ? "" : value);
    }
}
