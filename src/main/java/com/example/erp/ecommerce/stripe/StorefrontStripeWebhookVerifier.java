package com.example.erp.ecommerce.stripe;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

/** Verifies Stripe webhook authenticity and translates supported events. */
@Component
class StorefrontStripeWebhookVerifier {

    private final ObjectMapper json;
    private final String webhookSecret;

    StorefrontStripeWebhookVerifier(ObjectMapper json,
                                    @Value("${app.stripe.webhook-secret:}") String webhookSecret) {
        this.json = json;
        this.webhookSecret = webhookSecret;
    }

    boolean configured() {
        return webhookSecret.startsWith("whsec_");
    }

    Optional<StripeCheckoutSession> completedCheckout(String payload, String signature) {
        requireConfigured();
        verifySignature(payload, signature);
        JsonNode event = json.readTree(payload);
        if (!"checkout.session.completed".equals(event.path("type").asText())) {
            return Optional.empty();
        }
        JsonNode session = event.path("data").path("object");
        return Optional.of(new StripeCheckoutSession(
                session.path("id").asText(),
                session.path("client_reference_id").asText(),
                session.path("currency").asText(),
                session.path("amount_total").asLong(-1),
                session.path("payment_status").asText(),
                session.path("livemode").asBoolean(true),
                session.path("status").asText(),
                session.path("url").asText(null)));
    }

    private void verifySignature(String payload, String header) {
        if (header == null) {
            throw new IllegalArgumentException("Missing Stripe signature");
        }
        String timestamp = null;
        String expected = null;
        for (String part : header.split(",")) {
            if (part.startsWith("t=")) timestamp = part.substring(2);
            if (part.startsWith("v1=")) expected = part.substring(3);
        }
        if (timestamp == null || expected == null
                || Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp)) > 300) {
            throw new IllegalArgumentException("Invalid Stripe signature timestamp");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] actual = mac.doFinal((timestamp + "." + payload).getBytes(StandardCharsets.UTF_8));
            if (!MessageDigest.isEqual(actual, HexFormat.of().parseHex(expected))) {
                throw new IllegalArgumentException("Invalid Stripe signature");
            }
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException("Cannot verify Stripe signature", ex);
        }
    }

    private void requireConfigured() {
        if (!configured()) {
            throw new IllegalStateException("Storefront Stripe test mode is not configured");
        }
    }
}
