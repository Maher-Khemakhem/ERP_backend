package com.example.erp.ecommerce.stripe;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Stripe HTTP adapter. No order or inventory business rules belong here. */
@Component
class StorefrontStripeClient {

    private final ObjectMapper json;
    private final HttpClient http;
    private final String secretKey;
    private final String returnBaseUrl;

    @Autowired
    StorefrontStripeClient(ObjectMapper json,
                           @Value("${app.stripe.secret-key:}") String secretKey,
                           @Value("${app.stripe.storefront-return-base-url:}") String returnBaseUrl) {
        this(json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
                secretKey, returnBaseUrl);
    }

    StorefrontStripeClient(ObjectMapper json, HttpClient http, String secretKey, String returnBaseUrl) {
        this.json = json;
        this.http = http;
        this.secretKey = secretKey;
        this.returnBaseUrl = returnBaseUrl;
    }

    boolean configured() {
        return secretKey.startsWith("sk_test_") && returnBaseUrl.startsWith("http");
    }

    /** The storefront page Stripe sends the customer back to after paying. */
    String successUrl(UUID orderId) {
        return returnBase() + "?stripe_return=success&order=" + orderId;
    }

    private String returnBase() {
        return returnBaseUrl.endsWith("/") ? returnBaseUrl : returnBaseUrl + "/";
    }

    StripeCheckoutSession createCheckout(StorefrontStripeCheckout checkout, UUID orderId) {
        requireConfigured();
        String success = successUrl(orderId);
        String cancel = returnBase() + "?stripe_return=cancel&order=" + orderId;
        String form = "mode=payment&payment_method_types%5B0%5D=card"
                + "&line_items%5B0%5D%5Bprice_data%5D%5Bcurrency%5D=eur"
                + "&line_items%5B0%5D%5Bprice_data%5D%5Bunit_amount%5D=" + checkout.eurCents
                + "&line_items%5B0%5D%5Bprice_data%5D%5Bproduct_data%5D%5Bname%5D="
                + encode("Online order " + orderId)
                + "&line_items%5B0%5D%5Bquantity%5D=1"
                + "&client_reference_id=" + checkout.id
                + "&expires_at=" + Instant.now().plus(Duration.ofMinutes(31)).getEpochSecond()
                + "&success_url=" + encode(success) + "&cancel_url=" + encode(cancel);
        JsonNode session = request("POST", "/v1/checkout/sessions", form, checkout.id.toString());
        StripeCheckoutSession result = toSession(session);
        if (!result.sessionId().startsWith("cs_test_")
                || result.checkoutUrl() == null
                || !result.checkoutUrl().startsWith("https://checkout.stripe.com/")) {
            throw new IllegalStateException("Stripe returned an invalid test Checkout session");
        }
        return result;
    }

    StripeCheckoutSession retrieveCheckout(String sessionId) {
        requireConfigured();
        return toSession(request("GET", "/v1/checkout/sessions/" + sessionId, null, null));
    }

    private JsonNode request(String method, String path, String form, String idempotencyKey) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("https://api.stripe.com" + path))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + secretKey);
            if (idempotencyKey != null) {
                builder.header("Idempotency-Key", idempotencyKey);
            }
            if ("POST".equals(method)) {
                builder.header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form));
            } else {
                builder.GET();
            }
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException("Stripe Checkout request failed (HTTP " + response.statusCode() + ")");
            }
            return json.readTree(response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Stripe Checkout request interrupted", ex);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("Stripe Checkout is unavailable", ex);
        }
    }

    private static StripeCheckoutSession toSession(JsonNode session) {
        return new StripeCheckoutSession(
                session.path("id").asText(),
                session.path("client_reference_id").asText(),
                session.path("currency").asText(),
                session.path("amount_total").asLong(-1),
                session.path("payment_status").asText(),
                session.path("livemode").asBoolean(true),
                session.path("status").asText(),
                session.path("url").asText(null));
    }

    private void requireConfigured() {
        if (!configured()) {
            throw new IllegalStateException("Storefront Stripe test mode is not configured");
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
