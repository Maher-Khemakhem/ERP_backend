# ERP

This guide covers the entire project, including its subfolders. Review based on local source inspected on 2026-10-18. See the [root guide](../AGENTS.md) for project-wide rules. Improvement items are review findings or suggested follow-up work, not a claim that fixes have been implemented.

## Contents

Files: [.env.example](.env.example), [.gitattributes](.gitattributes), [.gitignore](.gitignore), [HELP.md](HELP.md), [mvnw](mvnw), [mvnw.cmd](mvnw.cmd), [pom.xml](pom.xml), [README.md](README.md).

Subfolders: [.github/](.github/), [.mvn/](.mvn/), [docs/](docs/), [src/](src/).

## Functionality

Builds and runs the Java 21 / Spring Boot 4.1 backend, using PostgreSQL, JPA, Flyway, Spring Security, and Spring Modulith.

The backend covers staff/customer authentication; products, FEFO lots, stock movements and reservations; unit/weight pricing and promotions; tills and cash/card sales; suppliers and purchasing; online carts, orders, expiry, fulfillment and pickup; and event-driven finance, journals, invoices, payments, and reporting.

## Positive points

- Business modules have service/event boundaries and shared Money/Quantity types.
- Includes domain tests, PostgreSQL integration tests, module verification, and CI.

- Sale completion and stock deduction share a transaction; online checkout reserves stock, creates the order, and clears the cart atomically.
- JWT validation checks issuer/audience, requires a secret of at least 32 bytes, and separates customer access from staff endpoints.
- Product-specific POS VAT, returned line VAT, real low-stock alert data, and supplier addresses are implemented despite older workspace caveats.

## Points to improve

- Actuator is absent from pom.xml despite management endpoint configuration.
- README and root caveats lag behind implemented security, VAT, supplier, and storefront changes.
- Several list endpoints return complete tables; add bounded pagination as data grows.

- Quantity rounds before its EACH integral check, so fractional unit input can be rounded rather than rejected.
- Role/enabled-state changes do not immediately revoke issued JWTs. Login limiting and scanner pairings are per JVM and disappear on restart.
- Image uploads trust declared MIME type/extension and use local disk; validate bytes and establish persistence/backup behavior.
- Overlapping promotions select the first matching result without explicit priority. Pricing/shared values lack dedicated test folders; finance listener/payment/report coverage is limited.
- Add database-backed simultaneous-delivery tests for event-key idempotency and payment-versus-expiry/cancellation races.
- Mock payment confirmation is supported and Stripe rejects live-mode payments; this is a demo/test payment integration.
- FlywayConfig creates identity tables outside versioned SQL, and the deprecated StorefrontOrderService retains an older cart snapshot contract; document these compatibility paths.

## Working in this folder

Run .\mvnw.cmd test or .\mvnw.cmd verify here; PostgreSQL integration tests require Docker. Supply JWT_SECRET with at least 32 bytes through the environment or ignored local .env. Preserve existing user changes.

