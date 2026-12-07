package com.example.erp.ecommerce.stripe;

/** Provider response normalized for the storefront payment workflow. */
record StripeCheckoutSession(String sessionId,
                             String clientReferenceId,
                             String currency,
                             long amountTotal,
                             String paymentStatus,
                             boolean liveMode,
                             String status,
                             String checkoutUrl) {
}
