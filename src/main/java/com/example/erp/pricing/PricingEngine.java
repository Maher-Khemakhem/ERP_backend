package com.example.erp.pricing;

import com.example.erp.shared.Money;
import com.example.erp.shared.Quantity;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * PricingEngine — domain service, point d'entrée PUBLIC et
 * SYNCHRONE du module Pricing.
 *
 * C'est la seule classe de ce module que POS a le droit d'appeler
 * directement (cf. package-info.java de pos : allowedDependencies =
 * {"pricing"}). Tout le reste du module (Promotion, PricingStrategy,
 * ProductPriceRepository) reste interne.
 *
 * Rôle : étant donné un produit, une quantité, et le prix de base,
 * calculer le prix final de la ligne — base price × stratégie de
 * quantité (unité/poids), puis remise éventuellement active.
 */
@Service
public class PricingEngine {

    private final ProductPriceRepository priceRepository;
    private final PromotionRepository promotionRepository;
    private final List<PricingStrategy> strategies;

    PricingEngine(ProductPriceRepository priceRepository,
                  PromotionRepository promotionRepository,
                  List<PricingStrategy> strategies) {
        this.priceRepository = priceRepository;
        this.promotionRepository = promotionRepository;
        this.strategies = strategies;
    }

    /**
     * Calcule le prix final d'une ligne de vente.
     *
     * @param productId identifiant du produit scanné
     * @param quantity  quantité (unités ou poids)
     * @return le prix final, remise(s) éligible(s) déjà appliquée(s)
     */
    public Money calculateLinePrice(UUID productId, Quantity quantity) {
        Money basePrice = priceRepository.findByProductId(productId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Aucun prix défini pour le produit : " + productId))
                .unitPrice();

        PricingStrategy strategy = strategyFor(quantity.unitType());
        Money lineTotal = strategy.calculateLinePrice(quantity, basePrice);

        return applyActivePromotion(productId, lineTotal);
    }

    /** Calculates the current selling price for one EACH or one kilogram. */
    public Money calculateUnitPrice(UUID productId, Quantity.UnitType unitType) {
        Quantity one = unitType == Quantity.UnitType.EACH
                ? Quantity.each(1)
                : new Quantity(java.math.BigDecimal.ONE, Quantity.UnitType.WEIGHT);
        return calculateLinePrice(productId, one);
    }

    /** Returns a current unit price without turning an unpublished price into an API error. */
    public Optional<Money> findUnitPrice(UUID productId, Quantity.UnitType unitType) {
        return priceRepository.findByProductId(productId)
                .map(price -> calculateUnitPrice(productId, unitType));
    }

    /**
     * The current unit price with the promotion behind it, so the online store can show the regular price struck
     * through. Empty when the product has no price. Without an active promotion {@code price} equals
     * {@code regularPrice}, {@code discountPercent} is 0 and {@code promotionEndsAt} is null.
     */
    public Optional<UnitPriceQuote> findUnitPriceQuote(UUID productId, Quantity.UnitType unitType) {
        return priceRepository.findByProductId(productId).map(stored -> {
            Quantity one = unitType == Quantity.UnitType.EACH
                    ? Quantity.each(1)
                    : new Quantity(java.math.BigDecimal.ONE, Quantity.UnitType.WEIGHT);
            Money regular = strategyFor(unitType).calculateLinePrice(one, stored.unitPrice());
            Optional<Promotion> promotion = activePromotion(productId);
            Money price = promotion.map(promo -> promo.applyTo(regular)).orElse(regular);
            return promotion.isPresent() && regular.isGreaterThan(price)
                    ? new UnitPriceQuote(price, regular, promotion.get().getDiscountPercent(),
                            promotion.get().getValidUntil())
                    : new UnitPriceQuote(price, regular, java.math.BigDecimal.ZERO, null);
        });
    }

    /** A product's current net unit price; {@code price} is what the customer pays. */
    public record UnitPriceQuote(Money price, Money regularPrice, java.math.BigDecimal discountPercent,
                                 Instant promotionEndsAt) {
    }

    private Optional<Promotion> activePromotion(UUID productId) {
        Instant now = Instant.now();
        return promotionRepository.findByProductId(productId).stream()
                .filter(promo -> promo.appliesTo(productId, now))
                .findFirst();
    }

    private PricingStrategy strategyFor(Quantity.UnitType unitType) {
        return strategies.stream()
                .filter(s -> s.supports(unitType))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "Aucune stratégie de tarification pour le type : " + unitType));
    }

    private Money applyActivePromotion(UUID productId, Money price) {
        return activePromotion(productId).map(promo -> promo.applyTo(price)).orElse(price);
    }
}
