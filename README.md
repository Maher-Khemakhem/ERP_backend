# Supermarket ERP backend

The `ERP` directory contains the Spring Boot REST API for the single-store supermarket ERP. It is a modular monolith: business capabilities are isolated as Spring Modulith modules, while PostgreSQL stores the application data and event-publication outbox.

The API owns authentication, inventory, pricing, point of sale, procurement, finance, and the customer storefront. Staff and online sales share the same stock authority. Public services coordinate operations that must succeed together; domain events connect accounting and alerts to committed business operations.

## Contents

- [Technology](#technology)
- [Modules](#modules)
- [System design](#system-design)
- [Local setup](#local-setup)
- [Configuration](#configuration)
- [Security and roles](#security-and-roles)
- [API conventions](#api-conventions)
- [REST endpoint map](#rest-endpoint-map)
- [Database migrations](#database-migrations)
- [API discovery and operations](#api-discovery-and-operations)
- [Tests and contribution rules](#tests-and-contribution-rules)
- [GitHub Actions](#github-actions)

## Technology

| Area | Technology |
| --- | --- |
| Runtime | Java 21 |
| Framework | Spring Boot 4.1 |
| Web/API | Spring MVC, Jakarta Validation |
| Persistence | Spring Data JPA, Hibernate |
| Database | PostgreSQL; integration tests use PostgreSQL 16 |
| Migrations | Flyway (V1 through V22, including V2.1) |
| Module boundaries/events | Spring Modulith 2.1, persistent JPA event publication registry |
| Security | Spring Security, HS256 JWT resource server, BCrypt passwords |
| API documentation | Springdoc OpenAPI / Swagger UI |

## Modules

All application code is under `src/main/java/com/example/erp/`.

| Module | Responsibility |
| --- | --- |
| `auth` | First-admin setup, login, JWTs, users, roles, enable/disable state, login rate limiting |
| `inventory` | Products, product families, unit types, VAT rates, product images, lots, FEFO stock, reorder points |
| `pricing` | Per-product prices and time-bounded percentage promotions |
| `pos` | Tills, cash sessions, transactions, payments, voids, and phone-scanner pairing |
| `procurement` | Suppliers, purchase orders, goods receiving, and low-stock alerts |
| `finance` | Double-entry journals, ledger views, P&L, supplier invoices/payments, and card settlement |
| `ecommerce` | Customer catalog/authentication, server-side carts, stock reservations, online orders, demo/Stripe test payments, expiry, fulfilment, and pickup |
| `shared` | Cross-module value objects and contracts such as `Money`, `Quantity`, and `DomainEvent` |

Cross-module interaction uses public services or events. The important event flows are:

```text
TransactionCompleted       -> finance records revenue, VAT, payment, and COGS
OnlineOrderConfirmed       -> finance records online revenue, VAT, payment, and COGS
GoodsReceived              -> finance records inventory and GRNI
CashSessionClosed          -> finance records cash deposits and over/short variance
LowStockThresholdReached   -> procurement creates a low-stock alert
```

Event publications are persisted by Spring Modulith. Finance uses stable business keys and unique constraints to prevent duplicate journal entries. See the event-processing design below for delivery and recovery limits.

## System design

### Runtime and module boundaries

The backend runs as one Spring Boot process against one PostgreSQL database. This lets POS, inventory, and online checkout share local database transactions, while module boundaries keep business responsibilities explicit.

```mermaid
flowchart LR
    Staff[Staff frontend] --> Edge[Caddy HTTPS boundary]
    Customer[Customer storefront] --> Edge
    Phone[Phone scanner] --> Edge
    subgraph Backend[Spring Boot modular monolith]
        API[Spring MVC and Spring Security]
        API --> Auth[Auth]
        API --> POS[POS]
        API --> Store[Ecommerce]
        API --> Procurement[Procurement]
        API --> Finance[Finance]
        POS --> Inventory[Inventory]
        POS --> Pricing[Pricing]
        Store --> Inventory
        Store --> Pricing
        Procurement --> Inventory
        POS -. business events .-> Registry[Persistent event publications]
        Store -. business events .-> Registry
        Procurement -. business events .-> Registry
        Inventory -. low-stock events .-> Registry
        Registry -. after commit .-> Finance
        Registry -. after commit .-> Procurement
    end
    Edge --> API
    Backend --> DB[(PostgreSQL)]
    Store --> Stripe[Stripe test Checkout]
    Stripe -. signed webhook .-> Edge
```

Within a module, requests normally follow `controller -> application service -> domain aggregate -> repository`. Aggregates own state transitions and invariants; services load them, coordinate work, save changes, and publish events. For example, `StockLevel` owns its lot entries and `OnlineOrder` owns payment and fulfilment transitions.

Module `package-info.java` files declare allowed dependencies. [ModularityTests](src/test/java/com/example/erp/ModularityTests.java) verifies the structure and generates module documentation. Use another module's public API or events instead of accessing its repositories or internal entities.

Ecommerce separates cart, checkout, payment, lifecycle, and query services. Stripe has dedicated HTTP, signature-verification, amount-conversion, and query components. [StorefrontOrderService](src/main/java/com/example/erp/ecommerce/StorefrontOrderService.java) remains a deprecated compatibility facade; new callers should use the focused services.

### Database ownership and schema evolution

Spring Data JPA repositories use Hibernate to map entities to PostgreSQL tables. Business tables live in `inventory`, `pricing`, `pos`, `procurement`, `finance`, and `ecommerce` schemas; identity tables live in `public`. Schemas organize ownership within the shared database; they do not create separate databases or enforce module access by themselves.

[FlywayConfig](src/main/java/com/example/erp/FlywayConfig.java) bootstraps the identity tables, stores migration history in `platform`, and runs migrations before JPA starts. Hibernate uses `ddl-auto: validate`, so changes to entity mappings require matching migrations. There is a targeted compatibility path for installations that need the V2.1 baseline after having already applied V3.

Database constraints enforce selected uniqueness and relationships, including product SKUs, per-product stock records, journal event keys, payment references, and Stripe checkout/session identifiers. Aggregate-owned child records have database relationships; many cross-module links remain logical UUID references without foreign keys. Application services must validate those references.

### Transaction boundaries and consistency

`@Transactional` makes each coordinated database operation commit or roll back as a unit. The main boundaries are:

| Operation | Changes in one database transaction |
| --- | --- |
| POS completion | Deduct every sale line, complete the ticket, update cash-session totals when applicable, publish the completion event |
| Purchase receipt | Receive every ordered line into inventory, mark the purchase order received, publish `GoodsReceived` |
| Online checkout | Recalculate quotes, reserve stock, create the pending order, clear the cart |
| Online payment confirmation | Consume reserved stock, confirm the order, publish `OnlineOrderConfirmed`; Stripe processing also updates its checkout record |
| Unpaid order cancellation/expiry | Change order status and release its stock reservation |

These operations use synchronous module services because their data must stay consistent immediately. Finance and low-stock listeners use `@ApplicationModuleListener` and run asynchronously after commit in their own transactions. Accounting is therefore eventually consistent: a sale can be committed before its journal becomes visible, and a finance-listener failure does not undo that sale.

### Concurrency control for stock and payments

Versioned entities such as stock levels, carts, orders, cash sessions, and supplier invoices use `@Version` to detect conflicting updates. A losing update rolls back instead of silently replacing newer data.

Inventory adds an important safeguard: [StockLevelRepository](src/main/java/com/example/erp/inventory/StockLevelRepository.java) loads mutations with `OPTIMISTIC_FORCE_INCREMENT`. Changing a child lot alone might otherwise leave the parent stock version untouched. Forcing the parent version forward makes POS sales, online reservations, releases, and reserved-stock sales participate in the same conflict check. If a cashier and an online customer both try to claim the last unit, both operations cannot commit successfully.

Stripe webhook processing and status reconciliation use `PESSIMISTIC_WRITE` on the checkout record, serializing those paths for an existing attempt. Unique order/session identifiers and `PAID` state checks add duplicate-processing protection. This does not extend a database transaction to Stripe's external systems.

Stock and optimistic-lock conflicts are exposed as HTTP `409`. The expiry scheduler catches optimistic conflicts and lets a later scan reconsider the order. There is no general automatic retry loop for failed business requests; callers should refresh the current state before deciding whether to retry.

### Persistent events and idempotency

Spring Modulith's database publication registry provides an outbox-style record of delivery to transactional listeners. The backend includes `spring-modulith-starter-jpa`; the `jdbc` properties in `application.yaml` should not be interpreted as evidence of a configured JDBC event repository.

The intended processing flow is:

1. Save the business aggregate and publish its event inside the originating transaction.
2. Persist publication records for participating listeners with that transaction.
3. After commit, execute each module listener in its own transaction.
4. Record successful completion; retain incomplete publications for recovery.

Finance derives keys from business identities, such as `online-sale:<orderId>`, looks for an existing journal, and uses a unique `event_key` constraint as the final duplicate barrier. Supplier payments similarly use unique payment references. Concurrent duplicate attempts can still encounter a database conflict rather than both returning success.

The registry supports resubmission of incomplete publications, but this application does not currently define an explicit resubmission scheduler or enable restart republishing in its configuration. Persistence alone is not an automatic recovery policy. The low-stock listener also currently inserts a new alert for each delivery without a deduplication key. Do not assume every listener is idempotent or that delivery is exactly once.

### Stock reservations and order state machines

Inventory maintains both on-hand and reserved quantities. Available stock is `on hand - reserved`; POS consumes available quantities, while online payment consumes quantities previously reserved at checkout. Lot allocation follows FEFO (first expire, first out).

```mermaid
stateDiagram-v2
    [*] --> PENDING_PAYMENT: checkout and reserve stock
    PENDING_PAYMENT --> CONFIRMED: payment and consume reservation
    PENDING_PAYMENT --> CANCELLED: permitted cancellation and release
    PENDING_PAYMENT --> EXPIRED: deadline reached and release
    CONFIRMED --> PREPARING: staff action
    PREPARING --> READY: generate pickup code
    READY --> COMPLETED: verify pickup code
    CANCELLED --> [*]
    EXPIRED --> [*]
    COMPLETED --> [*]
```

Expiry scans run every 60 seconds by default and select due pending orders using an indexed deadline query. Each expiry runs in a separate transaction that rechecks the state and deadline. Competing payment, cancellation, and expiry operations are protected by order and stock versions. Reservations and deadlines survive restarts because they are stored in PostgreSQL.

Starting Stripe Checkout extends the reservation deadline to at least 35 minutes from preparation. Customer/staff cancellation is blocked while a non-expired Stripe attempt exists. Paid orders cannot be cancelled through the unpaid-order flow; refunds and paid-order restocking are not implemented.

### External payment integration

Stripe is currently a **test-mode integration**, with EUR checkout amounts converted from TND using an explicitly configured rate. The original TND amount, conversion rate, and EUR cents are persisted together, so verification uses the saved quote.

- Checkout preparation persists an attempt before the external request. The Stripe client uses the attempt UUID as its `Idempotency-Key` and saves the returned session and URL afterward.
- Webhooks verify the raw payload with HMAC-SHA256, a five-minute timestamp tolerance, and a constant-time signature comparison.
- Confirmation checks the session, client reference, currency, amount, test-mode flag, and saved TND order total before consuming stock.
- Customer status reconciliation retrieves the session from Stripe and can apply the same completion logic when a webhook has not yet updated local state. A browser return URL alone does not prove payment.

The external request and database writes are separate steps, so partial failures remain possible. Reconciliation currently performs its network request while holding a checkout database lock; provider latency can therefore extend lock duration. There is no distributed transaction, automatic refund workflow, or background payment-reconciliation worker.

### Read paths, performance, and financial integrity

Read/query services are separated from mutation workflows in ecommerce, but both use the same database and entity model. This is a service-level separation of responsibilities; there is no separate CQRS read store or event-sourced aggregate history.

`@Transactional(readOnly = true)` marks query boundaries, and `open-in-view: false` keeps the persistence context out of HTTP rendering. V13 adds indexes for frequent relationship lookups; V18 adds a partial index for pending-order expiry. Stripe status lists use one `findByOrderIdIn` query instead of querying each order individually. These choices do not eliminate every N+1 query or establish performance at production scale; several list endpoints still return complete collections.

`Money` centralizes TND calculations with `BigDecimal`, three decimal places, and defined rounding. `Quantity` carries the unit type so inventory can validate `EACH` versus `WEIGHT`. Finance posts balanced double-entry journals and receives sale snapshots containing net revenue, VAT, gross payment, and cost of goods sold, rather than reconstructing a historical sale from current prices.

### Deployment scope and scaling limits

The current design targets one store with one shared database. Historical store tenancy and PostgreSQL row-level security were removed in V6. The backend has no configured sharding, read replicas, table partitioning, distributed cache, or Kafka/RabbitMQ integration.

JWT authentication is stateless, but some supporting state is local to a backend instance: scanner pairings and login-limit buckets are in memory, while product images live on disk. Running multiple instances would require a routing/shared-state strategy for those resources and deliberate coordination of expiry and event recovery. Database locking is one part of that design, not a complete scaling plan.

The existing tests verify module boundaries, fresh database migration/upgrade, and competing stock claims against real PostgreSQL. They provide evidence for specific correctness properties, rather than a production throughput or availability guarantee.

## Local setup

### Prerequisites

- Java 21
- PostgreSQL (integration tests use version 16)
- Docker running when executing the full Testcontainers-backed test suite
- A PostgreSQL database user that can create and update the application schema

### Create a database

```sql
CREATE DATABASE supermarket_erp_saas_dev;
```

### Configure the application

For local development, copy `.env.example` to `.env` in this directory and replace the example JWT secret. `application.yaml` imports that file automatically when the application is started from `ERP`.

```powershell
Copy-Item .env.example .env
# Edit .env and set JWT_SECRET to a private value of at least 32 bytes.
```

The database defaults are suitable only for a local PostgreSQL installation. The JWT secret has no default: the application refuses to start without `JWT_SECRET`.

### Run and test

```powershell
# Run the complete test suite
.\mvnw.cmd test

# Start the API on http://localhost:8080
.\mvnw.cmd spring-boot:run

# Build the executable JAR
.\mvnw.cmd package
```

Flyway runs the migrations during startup. Hibernate uses `ddl-auto: validate`; Flyway is the source of truth for schema changes.

## Configuration

| Environment variable | Default | Description |
| --- | --- | --- |
| `DB_URL` | `jdbc:postgresql://localhost:5432/supermarket_erp_saas_dev` | JDBC URL |
| `DB_USERNAME` | `postgres` | Database user |
| `DB_PASSWORD` | `postgres` | Local database password; replace outside local development |
| `JWT_SECRET` | required | HS256 secret, at least 32 bytes |
| `JWT_ISSUER` | `supermarket-erp` | JWT issuer claim |
| `JWT_AUDIENCE` | `supermarket-web` | JWT audience claim |
| `JWT_EXPIRATION_SECONDS` | `900` | Token lifetime; 15 minutes by default |
| `APP_UPLOAD_DIR` | `uploads/products` | Product image storage directory |
| `LOGIN_RATE_LIMIT_IP_CAPACITY` | `30` | Login attempts per IP window |
| `LOGIN_RATE_LIMIT_IP_WINDOW_SECONDS` | `60` | IP rate-limit window |
| `LOGIN_RATE_LIMIT_USERNAME_CAPACITY` | `10` | Login attempts per username window |
| `LOGIN_RATE_LIMIT_USERNAME_WINDOW_SECONDS` | `60` | Username rate-limit window |
| `LOGIN_RATE_LIMIT_MAX_BUCKETS` | `10000` | Maximum in-memory rate-limit buckets |
| `ECOMMERCE_PAYMENT_TIMEOUT_MINUTES` | `15` | Initial pending-order reservation lifetime; Stripe preparation can extend it |
| `ECOMMERCE_EXPIRY_SCAN_INTERVAL_MS` | `60000` | Delay between unpaid-order expiry scans |
| `STRIPE_SECRET_KEY` | empty | Stripe test secret key (`sk_test_...`) |
| `STRIPE_WEBHOOK_SECRET` | empty | Webhook signing secret (`whsec_...`) |
| `STRIPE_STOREFRONT_RETURN_BASE_URL` | empty | Storefront HTTP(S) URL used for checkout success/cancel returns |
| `STRIPE_TND_TO_EUR_RATE` | `0` | Explicit EUR-per-TND rate; must be positive to enable Stripe checkout |

The login limiter is in-memory and per backend instance. A multi-instance deployment also needs a shared edge or distributed limiter.

Never commit real database credentials or JWT secrets. Caddy is intended to be the public HTTPS boundary; Spring Boot binds to `127.0.0.1:8080` by default.

## Security and roles

Authentication is stateless. Send the token returned by login in every protected request:

```http
Authorization: Bearer <jwt>
```

| Role | Backend permissions |
| --- | --- |
| `ADMIN` | All staff areas, including user management |
| `MANAGER` | Inventory, pricing, POS, procurement, finance |
| `CASHIER` | POS |
| `INVENTORY_MANAGER` | Inventory, pricing, procurement |
| `ACCOUNTANT` | Finance |
| `CUSTOMER` | Storefront cart, checkout, owned orders, and customer Stripe routes |

Public endpoints include first-run setup, first-admin registration/login, customer registration/login, storefront catalog, product image reads, scanner-session routes, and the Stripe webhook. Scanner endpoints require a valid pairing token; the webhook requires a valid Stripe signature. Shared staff reads exclude `CUSTOMER` accounts, and storefront order queries are scoped to the authenticated customer. Mutations are role-protected by module. The frontend hides unavailable screens for usability, but the backend remains the security boundary.

`POST /api/auth/register` creates the first `ADMIN` only while the user table is empty. Once a user exists, that setup endpoint closes and staff account creation requires `ADMIN`. Customer self-registration remains available through `/api/store/auth/register`; changing roles and enabled state requires `ADMIN`.

## API conventions

- Base URL: `http://localhost:8080`
- Business endpoints start with `/api`.
- IDs are UUIDs.
- Dates use `yyyy-MM-dd`; timestamps use ISO-8601.
- `EACH` quantities must be whole numbers. `WEIGHT` quantities are kilograms with three-decimal precision.
- Money is Tunisian dinar (TND) with three decimal places. Request bodies use numeric values such as `12.500`; responses serialize money as strings such as `"12.500 TND"` or the plain money representation used by the endpoint.
- Validation and `IllegalArgumentException` failures return `400`, including many service-level not-found errors; some controllers explicitly return `404` for missing resources. Invalid state, insufficient stock, and optimistic-lock conflicts return `409`. Invalid login returns `401`; login throttling returns `429` with `Retry-After`. Other database failures are not all mapped to `409`.

Typical error response:

```json
{
  "timestamp": "2026-09-22T10:00:00Z",
  "status": 400,
  "error": "Bad Request",
  "message": "Human-readable explanation"
}
```

## REST endpoint map

The generated OpenAPI document is the authoritative contract for exact schemas. The main routes are listed here for orientation.

### Authentication

| Method | Path | Access |
| --- | --- | --- |
| `GET` | `/api/auth/setup-status` | Public |
| `POST` | `/api/auth/register` | Public, first user only |
| `POST` | `/api/auth/login` | Public |
| `GET` | `/api/auth/me` | Authenticated |
| `GET` | `/api/auth/users` | `ADMIN` |
| `POST` | `/api/auth/users` | `ADMIN` |
| `PATCH` | `/api/auth/users/{userId}/roles` | `ADMIN` |
| `PATCH` | `/api/auth/users/{userId}/enabled` | `ADMIN` |

First-admin and login request examples:

```json
{
  "username": "admin",
  "displayName": "Store Administrator",
  "password": "at-least-8-characters"
}
```

```json
{
  "username": "admin",
  "password": "at-least-8-characters"
}
```

### Inventory and pricing

| Method | Path | Purpose |
| --- | --- | --- |
| `GET`, `POST` | `/api/inventory/products` | List or create products |
| `GET`, `DELETE` | `/api/inventory/products/{productId}` | Read or delete a product |
| `GET`, `POST` | `/api/inventory/product-families` | List or create families |
| `GET` | `/api/inventory/stock` | Stock summary for all products |
| `GET` | `/api/inventory/stock/{productId}` | Lots and stock for one product |
| `POST` | `/api/inventory/receive-stock` | Receive one inventory lot |
| `POST` | `/api/inventory/product-images` | Upload an image as multipart field `file` |
| `GET` | `/uploads/products/{filename}` | Read an uploaded image |
| `GET`, `POST` | `/api/pricing/prices` | List prices or upsert a product price |
| `GET`, `DELETE` | `/api/pricing/prices/{productId}` | Read or delete a price |
| `GET`, `POST` | `/api/pricing/promotions` | List or create promotions |
| `GET` | `/api/pricing/promotions/{productId}` | List a product's promotions |
| `DELETE` | `/api/pricing/promotions/{promotionId}` | Deactivate a promotion |

Product creation accepts `sku`, `name`, optional `familyId` and `imageUrl`, `unitType`, `perishable`, `reorderPoint`, and `vatRate`. VAT defaults to 19 when omitted. Uploaded images are limited to 5 MB and are stored outside the database.

Pricing first calculates the base unit/weight price and then applies the first active promotion. POS line VAT is calculated from the product's catalog VAT rate, so a basket can contain products with different rates.

### E-commerce storefront

Customer-facing routes are grouped under `/api/store`. Catalog routes are
public; cart, checkout, and order routes require a JWT with the `CUSTOMER`
role.

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/api/store/auth/register` | Register a customer account |
| `POST` | `/api/store/auth/login` | Authenticate a customer |
| `GET` | `/api/store/products` | List/search online products and availability |
| `GET` | `/api/store/products/{productId}` | Read one online product |
| `GET` | `/api/store/cart` | Read the authenticated customer's cart |
| `POST` | `/api/store/cart/items` | Add a product quantity to the cart |
| `PUT` | `/api/store/cart/items/{productId}` | Replace a cart item quantity |
| `DELETE` | `/api/store/cart/items/{productId}` | Remove a cart item |
| `POST` | `/api/store/checkout` | Create a pending-payment order and reserve stock |
| `POST` | `/api/store/checkout/{orderId}/confirm-payment` | Confirm a demo card payment when no Stripe checkout exists |
| `GET` | `/api/store/orders` | List the authenticated customer's orders |
| `GET` | `/api/store/orders/{orderId}` | Read one owned order |
| `POST` | `/api/store/orders/{orderId}/cancel` | Cancel an unpaid order and release its reservation |

Cart changes do not reserve stock. Checkout recalculates prices and reserves
stock in the same transaction that creates the `PENDING_PAYMENT` order.
Payment confirmation commits the reserved stock and publishes
`OnlineOrderConfirmed` for Finance. Unpaid orders expire after the configured
timeout (`ECOMMERCE_PAYMENT_TIMEOUT_MINUTES`, 15 minutes by default, extended
when preparing Stripe Checkout); expiry and permitted cancellation return
reserved quantities to available stock.

Stripe test-mode routes:

| Method | Path | Purpose / access |
| --- | --- | --- |
| `GET` | `/api/store/stripe/config` | Report whether test checkout is configured; `CUSTOMER` |
| `GET` | `/api/store/stripe/orders/{orderId}/quote` | Quote EUR cents and conversion rate for an owned order; `CUSTOMER` |
| `POST` | `/api/store/stripe/orders/{orderId}/checkout` | Prepare/reuse a hosted test checkout; `CUSTOMER` |
| `GET` | `/api/store/stripe/orders/{orderId}/status` | Reconcile payment state with Stripe; `CUSTOMER` |
| `POST` | `/api/store/stripe/webhook` | Process a signed completion webhook; public route with signature verification |

Staff order-management routes are available separately under `/api/online-orders`
and require an `ADMIN`, `MANAGER`, or `CASHIER` token. Staff can list and inspect
orders, then advance paid orders through `CONFIRMED -> PREPARING -> READY`.
Moving to `READY` generates a customer pickup code; completing pickup verifies
that code, records the staff username/time, clears the code, and moves the order
to `COMPLETED`. Staff may cancel only unpaid orders without an active Stripe
attempt; refunds and paid-order restocking are not implemented.

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/api/online-orders` | List online orders for staff |
| `GET` | `/api/online-orders/{orderId}` | Read an order with its lines and totals |
| `PATCH` | `/api/online-orders/{orderId}/status` | Advance fulfilment status using `{ "status": "PREPARING" }` |
| `POST` | `/api/online-orders/{orderId}/pickup` | Verify `{ "code": "customer-pickup-code" }` and complete pickup |
| `POST` | `/api/online-orders/{orderId}/cancel` | Cancel an unpaid order and release its reservation |

### Point of sale

| Method | Path | Purpose |
| --- | --- | --- |
| `GET`, `POST` | `/api/pos/tills` | List or create tills |
| `GET` | `/api/pos/tills/{tillId}` | Read a till |
| `POST` | `/api/pos/sessions/open` | Open a cash session |
| `GET` | `/api/pos/sessions/{cashSessionId}` | Read a session |
| `GET` | `/api/pos/sessions/active?tillId={tillId}` | Find the active session |
| `POST` | `/api/pos/sessions/{cashSessionId}/close` | Close a session and publish cash variance |
| `GET`, `POST` | `/api/pos/transactions` and `/api/pos/transactions/start` | List or start transactions |
| `GET` | `/api/pos/transactions/{transactionId}` | Read a transaction |
| `POST` | `/api/pos/transactions/{transactionId}/lines` | Add a product line |
| `DELETE` | `/api/pos/transactions/{transactionId}/lines/{lineId}` | Remove a line |
| `POST` | `/api/pos/transactions/{transactionId}/complete` | Complete a cash/card sale |
| `POST` | `/api/pos/transactions/{transactionId}/void` | Void an in-progress transaction |
| `DELETE` | `/api/pos/transactions/{transactionId}` | Delete an in-progress transaction |
| `POST` | `/api/pos/transactions/{transactionId}/scanner-session` | Create a 30-minute phone pairing |
| `POST` | `/api/pos/scanner-sessions/{sessionId}/scans` | Submit a scan with `X-Scanner-Token` |
| `DELETE` | `/api/pos/scanner-sessions/{sessionId}` | Close a phone pairing |

Completing a sale validates payment, deducts stock in FEFO order, and publishes `TransactionCompleted` in the same transaction. If stock is insufficient, the sale is rolled back. Cash must cover the total; card amount must equal it exactly.

### Procurement

| Method | Path | Purpose |
| --- | --- | --- |
| `GET`, `POST` | `/api/procurement/suppliers` | List or create suppliers |
| `GET`, `PUT`, `DELETE` | `/api/procurement/suppliers/{id}` | Read, update, or delete a supplier |
| `GET`, `POST` | `/api/procurement/orders` | List or create draft orders |
| `GET` | `/api/procurement/orders/{id}` | Read an order |
| `POST` | `/api/procurement/orders/{id}/place` | Move `DRAFT` to `PLACED` |
| `POST` | `/api/procurement/orders/{id}/cancel` | Cancel a draft or placed order |
| `POST` | `/api/procurement/orders/{id}/receive` | Receive all order lines into inventory |
| `GET` | `/api/procurement/alerts` | List low-stock alerts |
| `POST` | `/api/procurement/alerts/{id}/acknowledge` | Acknowledge an alert |

Order status is `DRAFT -> PLACED -> RECEIVED`; draft and placed orders can be cancelled. A receipt must include every order line exactly once and match its ordered quantity and unit. Supplier address is persisted.

### Finance

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/api/finance/ledger` | Flattened ledger view |
| `GET` | `/api/finance/journals` | Balanced journal entries and lines |
| `GET` | `/api/finance/reports/profit-and-loss` | P&L; optional `from` and `to` dates |
| `GET`, `POST` | `/api/finance/supplier-invoices` | List or create supplier invoices |
| `POST` | `/api/finance/supplier-invoices/{invoiceId}/payments` | Pay an invoice |
| `POST` | `/api/finance/settlements/card` | Settle card clearing to the bank |

The P&L defaults to the current month. Journal entries must balance. Event keys, invoice numbers, payment references, and settlement references provide idempotency where applicable.

## Database migrations

Flyway applies all scripts in `src/main/resources/db/migration/` in order:

| Versions | Scope |
| --- | --- |
| V1-V2 | Platform tables and business schemas |
| V2.1 | Core business tables required by V3 and later migrations |
| V3-V6 | Historical tenancy experiment and its removal for the single-store model |
| V7-V8 | Product catalog metadata and normalized product families |
| V9-V11 | Spring Modulith event-publication schema fixes |
| V12 | Supplier address |
| V13 | Performance indexes |
| V14-V18 | Storefront catalog, orders, customer role, and unpaid-order expiry |
| V19 | Historical POS Stripe checkout tables |
| V20 | Ecommerce Stripe checkout, saved conversion quotes, and payment status |
| V21 | Remove the POS Stripe checkout integration |
| V22 | Online-order pickup codes and pickup audit fields |

Do not edit an applied migration. Add a new versioned migration for every schema change. Existing databases that reached V3 or later before V2.1 was added apply V2.1 once out of order; the migration only creates missing tables.

## API discovery and operations

With the backend running:

- Swagger UI: `http://localhost:8080/swagger-ui/index.html`
- OpenAPI JSON: `http://localhost:8080/v3/api-docs`

Management endpoint properties are present in `application.yaml`, but `spring-boot-starter-actuator` is not currently declared in `pom.xml`; do not assume `/actuator/health` or `/actuator/modulith` is available until that dependency is added.

For Windows backup, restore, and scheduled jobs, see [`../ops/windows/README.md`](../ops/windows/README.md). Test a restore against a separate database before relying on a backup.

## Tests and contribution rules

```powershell
.\mvnw.cmd test
```

The full suite uses Testcontainers for fresh-database migration and stock-concurrency tests, so Docker must be running. Test configuration supplies a test-only JWT secret.

| Verification | Source |
| --- | --- |
| Fresh installation and upgrade preserve business data | [FreshDatabaseMigrationIntegrationTest](src/test/java/com/example/erp/FreshDatabaseMigrationIntegrationTest.java) |
| Concurrent POS completions and POS-versus-online claims cannot both consume the last unit | [ConcurrentStockDeductionIntegrationTest](src/test/java/com/example/erp/inventory/ConcurrentStockDeductionIntegrationTest.java) |
| Reserved stock consumption | [ReservedStockSaleTest](src/test/java/com/example/erp/inventory/ReservedStockSaleTest.java) |
| Checkout, payment, cancellation/expiry, and pickup rules | [Order tests](src/test/java/com/example/erp/ecommerce/order/) |
| Stripe test checkout and payment verification | [StorefrontStripeCheckoutServiceTest](src/test/java/com/example/erp/ecommerce/stripe/StorefrontStripeCheckoutServiceTest.java) |
| Allowed module dependencies | [ModularityTests](src/test/java/com/example/erp/ModularityTests.java) |

Additional tests cover authentication/rate limiting, POS and scanner sessions, procurement state changes, and balanced finance journals.

## GitHub Actions

`.github/workflows/ci.yml` runs `mvn verify` on pushes, pull requests, and manual runs with Java 21 and Docker support for Testcontainers. Successful push and manual runs attach the tested executable JAR as a `backend-<commit SHA>` artifact for 14 days. Pull requests run the checks without publishing an artifact.

The workflow belongs to the `ERP_backend` repository. The local Docker and Kubernetes deployment files are outside that repository and are not part of this workflow.

When changing the backend:

- Keep module boundaries intact; use public services or events across modules.
- Keep aggregate changes inside service transactions.
- Publish events after the aggregate is saved.
- Preserve `Money` and `Quantity` validation, especially `EACH` versus `WEIGHT`.
- Add focused tests for state transitions, rollback behavior, listeners, and boundaries.
- Replace the local JWT/database defaults and restrict CORS before any shared deployment.
