package com.example.erp.procurement;

import com.example.erp.shared.DomainEvent;
import com.example.erp.shared.Money;
import com.example.erp.shared.Quantity;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * PurchaseOrder — aggregate root représentant une commande passée à
 * un fournisseur : des lignes (produit + quantité + prix d'achat),
 * qui passe par des statuts jusqu'à la réception marchandise.
 *
 * C'est PurchaseOrderLine et non TransactionLine qui vit ici — bien
 * que conceptuellement similaires (produit + quantité + prix), ce
 * sont deux entités séparées dans deux modules différents. On aurait
 * pu être tenté de les fusionner ou de les faire hériter d'une classe
 * commune ; on ne le fait pas, car POS et Procurement n'ont aucune
 * raison de partager un type concret — seule la coïncidence de
 * structure les rapproche, pas leur sens métier.
 */
@Entity
@Table(name = "purchase_order", schema = "procurement")
public class PurchaseOrder {

    @Id
    private UUID id;

    @Column(name = "supplier_id", nullable = false)
    private UUID supplierId;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @JoinColumn(name = "purchase_order_id")
    private List<PurchaseOrderLine> lines = new ArrayList<>();

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PurchaseOrderStatus status;

    @Column(name = "placed_at", nullable = false)
    private Instant placedAt;

    /** When the order was last asked to be e-mailed to the supplier (placing it, or a re-send). Null: never. */
    @Column(name = "supplier_email_requested_at")
    private Instant supplierEmailRequestedAt;

    /** When the last request was handed to the mail server. */
    @Column(name = "supplier_emailed_at")
    private Instant supplierEmailedAt;

    @Column(name = "supplier_email_to", length = 255)
    private String supplierEmailTo;

    /** Why the last request was not sent; null when it was sent or is still pending. */
    @Column(name = "supplier_email_error", length = 500)
    private String supplierEmailError;

    @Transient
    private final List<DomainEvent> domainEvents = new ArrayList<>();

    protected PurchaseOrder() {
        // requis par JPA/Hibernate
    }

    private PurchaseOrder(UUID id, UUID supplierId) {
        this.id = Objects.requireNonNull(id);
        this.supplierId = Objects.requireNonNull(supplierId);
        this.status = PurchaseOrderStatus.DRAFT;
        this.placedAt = Instant.now();
    }

    public static PurchaseOrder draft(UUID supplierId) {
        return new PurchaseOrder(UUID.randomUUID(), supplierId);
    }

    public void addLine(UUID productId, Quantity quantity, Money unitCost) {
        requireStatus(PurchaseOrderStatus.DRAFT);
        lines.add(PurchaseOrderLine.of(productId, quantity, unitCost));
    }

    /**
     * Envoie la commande au fournisseur — fige les lignes, publie l'événement, et demande l'envoi du bon de
     * commande par e-mail (fait en arrière-plan par {@link PurchaseOrderEmailListener}).
     */
    public void place() {
        requireStatus(PurchaseOrderStatus.DRAFT);
        if (lines.isEmpty()) {
            throw new IllegalStateException("Impossible d'envoyer une commande sans lignes");
        }
        this.status = PurchaseOrderStatus.PLACED;
        domainEvents.add(PurchaseOrderPlaced.of(id, supplierId, lineSnapshots()));
        requestSupplierEmail();
    }

    /** Asks for the order to be e-mailed to the supplier again (e.g. after fixing the supplier's address). */
    public void resendToSupplier() {
        if (status != PurchaseOrderStatus.PLACED) {
            throw new IllegalStateException(
                    "Seule une commande passée (en attente de livraison) peut être renvoyée au fournisseur.");
        }
        if (supplierEmailStatus() == SupplierEmailStatus.PENDING) {
            throw new IllegalStateException("L'envoi de cette commande au fournisseur est déjà en cours.");
        }
        requestSupplierEmail();
    }

    /** Where the e-mail to the supplier stands, or null when it was never requested (draft orders). */
    public SupplierEmailStatus supplierEmailStatus() {
        if (supplierEmailRequestedAt == null) return null;
        if (supplierEmailError != null) return SupplierEmailStatus.NOT_SENT;
        if (supplierEmailedAt != null && !supplierEmailedAt.isBefore(supplierEmailRequestedAt)) {
            return SupplierEmailStatus.SENT;
        }
        return SupplierEmailStatus.PENDING;
    }

    /**
     * True when the e-mail request made at {@code requestedAt} still has to be sent: it is the latest request and it
     * has not been sent or refused yet. A retried or superseded event therefore sends nothing.
     */
    boolean awaitsSupplierEmail(Instant requestedAt) {
        return requestedAt.equals(supplierEmailRequestedAt) && supplierEmailStatus() == SupplierEmailStatus.PENDING;
    }

    void recordSupplierEmailSent(String to, Instant at) {
        supplierEmailedAt = at;
        supplierEmailTo = to;
        supplierEmailError = null;
    }

    void recordSupplierEmailNotSent(String to, String reason) {
        supplierEmailTo = to;
        supplierEmailError = reason.length() > 500 ? reason.substring(0, 500) : reason;
    }

    private void requestSupplierEmail() {
        // Microsecond precision: the time is stored in PostgreSQL and must compare equal when the event comes back.
        Instant requestedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        supplierEmailRequestedAt = requestedAt;
        supplierEmailError = null;
        domainEvents.add(PurchaseOrderEmailRequested.of(id, requestedAt));
    }

    /**
     * Quantity × unit cost of every line, rounded to the millime (TND has three decimals). Finance books this amount
     * at receipt and clears exactly the same amount when the supplier invoice arrives.
     */
    public Money totalCost() {
        return Money.of(lines.stream()
                .map(l -> l.getUnitCost().amount().multiply(l.getQuantity().value()))
                .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add));
    }

    /** Cancels an order that has not been received yet. */
    public void cancel() {
        if (status != PurchaseOrderStatus.DRAFT && status != PurchaseOrderStatus.PLACED) {
            throw new IllegalStateException(
                    "Commande " + id + " : seule une commande DRAFT ou PLACED peut être annulée");
        }
        this.status = PurchaseOrderStatus.CANCELLED;
        domainEvents.clear();
    }

    /**
     * Marque la commande comme reçue. Ne crée PAS elle-même les Lot
     * dans Inventory — publie GoodsReceived, qu'Inventory écoutera
     * pour créer ses propres lots avec dates de péremption.
     */
    public void markReceived(List<GoodsReceived.ReceiptLine> receiptLines) {
        requireStatus(PurchaseOrderStatus.PLACED);
        if (receiptLines == null || receiptLines.isEmpty()) {
            throw new IllegalArgumentException("A receipt must contain at least one line");
        }
        this.status = PurchaseOrderStatus.RECEIVED;
        domainEvents.add(GoodsReceived.of(id, supplierId, receiptLines));
    }

    private List<PurchaseOrderPlaced.LineItem> lineSnapshots() {
        return lines.stream()
                .map(l -> new PurchaseOrderPlaced.LineItem(l.getProductId(), l.getQuantity(), l.getUnitCost()))
                .toList();
    }

    private void requireStatus(PurchaseOrderStatus expected) {
        if (status != expected) {
            throw new IllegalStateException(
                    "Commande " + id + " : statut attendu " + expected + ", statut actuel " + status);
        }
    }

    public UUID getId() {
        return id;
    }

    public List<PurchaseOrderLine> getLines() {
        return List.copyOf(lines);
    }

    public UUID getSupplierId() {
        return supplierId;
    }

    public PurchaseOrderStatus getStatus() {
        return status;
    }

    public List<DomainEvent> domainEvents() {
        return List.copyOf(domainEvents);
    }

    public void clearDomainEvents() {
        domainEvents.clear();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PurchaseOrder other)) return false;
        return id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    public Instant getPlacedAt() {
        return placedAt;
    }

    public Instant getSupplierEmailedAt() {
        return supplierEmailedAt;
    }

    public Instant getSupplierEmailRequestedAt() {
        return supplierEmailRequestedAt;
    }

    public String getSupplierEmailTo() {
        return supplierEmailTo;
    }

    public String getSupplierEmailError() {
        return supplierEmailError;
    }

    public enum PurchaseOrderStatus {
        DRAFT, PLACED, RECEIVED, CANCELLED
    }

    /** Where the e-mail sending a placed purchase order to its supplier stands. */
    public enum SupplierEmailStatus {
        PENDING, SENT, NOT_SENT
    }
}
