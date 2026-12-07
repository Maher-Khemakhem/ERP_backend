package com.example.erp.ecommerce.stripe;

import com.example.erp.ecommerce.order.OnlineOrder;
import com.example.erp.ecommerce.order.OnlineOrderStatus;
import com.example.erp.ecommerce.order.StorefrontOrderPaymentService;
import com.example.erp.ecommerce.order.StorefrontOrderQueryService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Coordinates the storefront's Stripe checkout workflow. */
@Service
class StorefrontStripeCheckoutService {

    record Configuration(boolean enabled, String currency, BigDecimal rate,
                         long minimumAmountCents, long maximumAmountCents) {
    }

    record Quote(String currency, BigDecimal tndAmount, long amountCents, BigDecimal rate) {
    }

    record CheckoutResult(String url, Quote quote) {
    }

    record StripeCheckoutVerified(String sessionId, String clientReferenceId,
                                  String currency, long amountTotal,
                                  String paymentStatus, boolean liveMode) {
    }

    private final StorefrontOrderQueryService orders;
    private final StorefrontOrderPaymentService payments;
    private final StorefrontStripeCheckoutRepository checkouts;
    private final StorefrontStripeClient stripeClient;
    private final StorefrontStripeWebhookVerifier webhooks;
    private final StorefrontStripeAmountConverter amounts;

    StorefrontStripeCheckoutService(StorefrontOrderQueryService orders,
                                    StorefrontOrderPaymentService payments,
                                    StorefrontStripeCheckoutRepository checkouts,
                                    StorefrontStripeClient stripeClient,
                                    StorefrontStripeWebhookVerifier webhooks,
                                    StorefrontStripeAmountConverter amounts) {
        this.orders = orders;
        this.payments = payments;
        this.checkouts = checkouts;
        this.stripeClient = stripeClient;
        this.webhooks = webhooks;
        this.amounts = amounts;
    }

    boolean configured() {
        return stripeClient.configured() && webhooks.configured() && amounts.configured();
    }

    Configuration configuration() {
        return new Configuration(configured(), "EUR", amounts.rate(),
                StorefrontStripeAmountConverter.MINIMUM_AMOUNT_CENTS,
                StorefrontStripeAmountConverter.MAXIMUM_AMOUNT_CENTS);
    }

    Quote quote(String username, UUID orderId) {
        requireConfigured();
        OnlineOrder order = orders.getOrder(username, orderId);
        if (order.getStatus() != OnlineOrderStatus.PENDING_PAYMENT
                || !Instant.now().isBefore(order.getExpiresAt())) {
            throw new IllegalStateException("Only an unexpired pending order can start Stripe Checkout");
        }
        var existing = checkouts.findByOrderId(orderId);
        if (existing.isPresent()) {
            return quote(existing.get());
        }
        var converted = amounts.convert(order.getTotalAmount());
        return new Quote("EUR", converted.tndAmount(), converted.eurCents(), converted.rate());
    }

    CheckoutResult create(String username, UUID orderId) {
        Quote quote = quote(username, orderId);
        StorefrontStripeCheckout checkout = payments.prepareStripeCheckout(
                username, orderId, quote.rate(), quote.amountCents());
        if ("EXPIRED".equals(checkout.status)) {
            throw new IllegalStateException("Stripe Checkout expired; cancel this order and place a new one");
        }
        if (checkout.checkoutUrl != null && checkout.checkoutSessionId != null) {
            // Never reopen a session Stripe has already closed: it only shows "Vous avez terminé".
            // A missed webhook leaves a paid session PENDING here, so settle it now and go to the success page.
            StripeCheckoutSession previous = stripeClient.retrieveCheckout(checkout.checkoutSessionId);
            if ("paid".equals(previous.paymentStatus())) {
                completeIfPaid(checkout, verified(previous));
                return new CheckoutResult(stripeClient.successUrl(orderId), quote(checkout));
            }
            if ("expired".equals(previous.status())) {
                checkout.status = "EXPIRED";
                checkouts.save(checkout);
                throw new IllegalStateException("Stripe Checkout expired; cancel this order and place a new one");
            }
            return new CheckoutResult(checkout.checkoutUrl, quote(checkout));
        }

        StripeCheckoutSession session = stripeClient.createCheckout(checkout, orderId);
        checkout.checkoutSessionId = session.sessionId();
        checkout.checkoutUrl = session.checkoutUrl();
        checkout.status = "PENDING";
        checkouts.save(checkout);
        return new CheckoutResult(checkout.checkoutUrl, quote(checkout));
    }

    @Transactional
    String reconcile(String username, UUID orderId) {
        orders.getOrder(username, orderId);
        StorefrontStripeCheckout checkout = checkouts.lockByOrderId(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Stripe Checkout not found"));
        if ("PAID".equals(checkout.status) || checkout.checkoutSessionId == null) {
            return checkout.status;
        }

        StripeCheckoutSession session = stripeClient.retrieveCheckout(checkout.checkoutSessionId);
        if ("expired".equals(session.status())) {
            checkout.status = "EXPIRED";
            checkouts.save(checkout);
            return checkout.status;
        }
        completeIfPaid(checkout, verified(session));
        return checkout.status;
    }

    @Transactional
    void completeFromWebhook(StripeCheckoutVerified event) {
        var checkout = checkouts.lockBySessionId(event.sessionId());
        if (checkout.isPresent()) {
            completeIfPaid(checkout.get(), event);
            return;
        }
        try {
            UUID attemptId = UUID.fromString(event.clientReferenceId());
            if (checkouts.existsById(attemptId)) {
                throw new IllegalStateException("Stripe order session is still being saved; retry webhook");
            }
        } catch (IllegalArgumentException ignored) {
            // A Checkout from another integration has no matching online order.
        }
    }

    @Transactional
    void webhook(String payload, String signature) {
        requireConfigured();
        webhooks.completedCheckout(payload, signature)
                .map(StorefrontStripeCheckoutService::verified)
                .ifPresent(this::completeFromWebhook);
    }

    private void completeIfPaid(StorefrontStripeCheckout checkout, StripeCheckoutVerified event) {
        if ("PAID".equals(checkout.status) || !"paid".equals(event.paymentStatus())) {
            return;
        }
        if (!checkout.checkoutSessionId.equals(event.sessionId())
                || !checkout.id.toString().equals(event.clientReferenceId())
                || !"eur".equals(event.currency())
                || event.amountTotal() != checkout.eurCents
                || event.liveMode()) {
            throw new IllegalStateException("Stripe Checkout does not match the saved test-mode order quote");
        }
        OnlineOrder order = orders.getOrderForStaff(checkout.orderId);
        if (order.getTotalAmount().amount().compareTo(checkout.tndAmount) != 0) {
            throw new IllegalStateException("Online order total changed after payment; manual refund required");
        }
        payments.confirmStripePayment(checkout.orderId, "STRIPE-" + checkout.checkoutSessionId);
        checkout.status = "PAID";
        checkouts.save(checkout);
    }

    private void requireConfigured() {
        if (!configured()) {
            throw new IllegalStateException("Storefront Stripe test mode is not configured");
        }
    }

    private static Quote quote(StorefrontStripeCheckout checkout) {
        return new Quote("EUR", checkout.tndAmount, checkout.eurCents, checkout.rate);
    }

    private static StripeCheckoutVerified verified(StripeCheckoutSession session) {
        return new StripeCheckoutVerified(
                session.sessionId(),
                session.clientReferenceId(),
                session.currency(),
                session.amountTotal(),
                session.paymentStatus(),
                session.liveMode());
    }
}
