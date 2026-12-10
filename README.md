# Enterprise E-Commerce RESTful API

[![CI](https://github.com/FathiMurad/ecommerce-api/actions/workflows/ci.yml/badge.svg)](https://github.com/FathiMurad/ecommerce-api/actions/workflows/ci.yml)
[![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.1.2-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Docker](https://img.shields.io/badge/Docker_Compose-Enabled-2496ED?logo=docker&logoColor=white)](https://www.docker.com/)
[![Prometheus](https://img.shields.io/badge/Prometheus-Metrics-E6522C?logo=prometheus&logoColor=white)](https://prometheus.io/)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

A production-minded, secure, and containerized backend REST API for an enterprise supermarket e-commerce platform built with **Spring Boot 4.1.2**, **Java 21**, **Spring Security (Stateless JWT)**, **Hibernate / Spring Data JPA**, and **PostgreSQL 16**.

---

## Getting Started

### Prerequisites

- **Docker & Docker Compose** (recommended for one-command startup)
- **Java 21 (JDK 21)** & **PostgreSQL 16** (if running locally outside Docker)

### 1. Configure Environment Variables

Copy `.env.example` to `.env` and replace the `CHANGE_ME` placeholders with strong secrets:

```bash
cp .env.example .env

```

* `JWT_SECRET_KEY`: Base64-encoded secret of at least 256 bits (e.g., `openssl rand -base64 32`).
* `SECURITY_PEPPER`: Global HMAC-SHA256 secret of at least 32 characters.
* `DB_PASSWORD`: PostgreSQL password.

> **Fail-Fast Startup:** Leaving `CHANGE_ME` in `JWT_SECRET_KEY` or `SECURITY_PEPPER` (or providing a weak key) intentionally causes the application to fail on startup. Choose a strong `DB_PASSWORD` as well (not enforced).

| Variable | Required | Default | Description |
| --- | --- | --- | --- |
| `DB_NAME` | Yes | `ecommerce_db` | PostgreSQL database name |
| `DB_USERNAME` | Yes | `postgres` | PostgreSQL database user |
| `DB_PASSWORD` | Yes | — | PostgreSQL password (use a strong value) |
| `JWT_SECRET_KEY` | Yes | — | Base64-encoded HMAC-SHA256 signing key (>= 256 bits) |
| `SECURITY_PEPPER` | Yes | — | Global server-side HMAC-SHA256 password pepper (>= 32 chars) |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | No | *(empty)* | Seeds initial `ROLE_ADMIN` account on startup; skipped if blank |
| `CUSTOMER_EMAIL` / `CUSTOMER_PASSWORD` | No | *(empty)* | Seeds initial `ROLE_CUSTOMER` account on startup; skipped if blank |
| `CATALOG_SEEDING_ENABLED` | No | `true` | Seeds initial supermarket categories and products when `true` |
| `CORS_ALLOWED_ORIGINS` | No | `http://localhost:3000,http://localhost:5173` | Comma-separated allowed browser origins |
| `SWAGGER_ENABLED` | No | `false` (`true` in `.env.example`) | Enables `/swagger-ui.html` and `/v3/api-docs` |

### 2. Run with Docker Compose

Build and start PostgreSQL 16 and the API container:

```bash
docker compose up --build

```

* **API Base URL**: `http://localhost:8080`
* **Health Check**: `http://localhost:8080/actuator/health`
* **Swagger UI**: `http://localhost:8080/swagger-ui.html` (active only when `SWAGGER_ENABLED=true`)
* **OpenAPI Spec**: `http://localhost:8080/v3/api-docs` (active only when `SWAGGER_ENABLED=true`)

### 3. Run Locally (Without Docker for the App)

Spring Boot does not load `.env` files automatically. Start PostgreSQL on `localhost:5432` (with database `ecommerce_db`), export the variables from `.env`, and activate the `local` profile:

**Linux / macOS (Bash):**

```bash
set -a && source .env && set +a
./mvnw spring-boot:run -Dspring-boot.run.profiles=local

```

**Windows (PowerShell):**

```powershell
Get-Content .env | Where-Object { $_ -and $_ -notmatch '^\s*#' } | ForEach-Object {
    $name, $value = $_ -split '=', 2
    [Environment]::SetEnvironmentVariable($name.Trim(), $value.Trim(), 'Process')
}
./mvnw spring-boot:run "-Dspring-boot.run.profiles=local"

```

### 4. Running Integration Tests

The 61 integration and service tests run against a live PostgreSQL instance (`jdbc:postgresql://localhost:5432/ecommerce_db` by default in `src/test/resources/application.properties`). Because `spring.datasource.password` is intentionally bound to `${SPRING_DATASOURCE_PASSWORD}` with no hardcoded fallback, set it in your environment before running Maven. The test suite writes test records (users, carts, orders) to the target database, so consider pointing `SPRING_DATASOURCE_URL` at a dedicated test database when running alongside local development data:

**Windows (PowerShell):**

```powershell
$env:SPRING_DATASOURCE_PASSWORD = (Get-Content .env | Where-Object { $_ -match '^DB_PASSWORD=' }) -replace '^DB_PASSWORD=', ''
./mvnw verify

```

**Linux / macOS (Bash):**

```bash
export SPRING_DATASOURCE_PASSWORD=$(grep '^DB_PASSWORD=' .env | cut -d '=' -f2-)
./mvnw verify

```

---

## API & Guest Cart Flow

### Guest Cart Token Lifecycle

Anonymous shoppers do not need an account to browse, manage a cart, checkout, or pay:

1. **Create / Add Item**: Call `POST /api/cart/items` without an `Authorization` header. The server lazily creates a persistent guest cart and returns a UUID `cartToken` field in the JSON response body (`CartResponse`).
2. **Subsequent Cart & Checkout Calls**: Pass that UUID back in the `X-Cart-Token` request header on `GET /api/cart`, `PUT /api/cart/items/{productId}`, `DELETE /api/cart/items/{productId}`, `DELETE /api/cart`, and `POST /api/orders/checkout`.
3. **Cart Merge**: When an authenticated user calls any cart endpoint or `POST /api/orders/checkout` with an `X-Cart-Token` header, the guest cart items are merged into the user's cart.

### Endpoints & Access Control

| Domain | Method & Path | Access | Description |
| --- | --- | --- | --- |
| **Auth** | `POST /api/auth/register` | Public | Register a `ROLE_CUSTOMER` account |
| **Auth** | `POST /api/auth/login` | Public | Authenticate user and return a 24-hour JWT Bearer token |
| **Categories** | `GET /api/categories`, `GET /api/categories/{id}` | Public | List all product categories or fetch a single category |
| **Categories** | `POST / PUT / DELETE /api/categories/**` | `ADMIN` | Create, update, or delete categories |
| **Products** | `GET /api/products`, `GET /api/products/{id}`, `GET /api/products/category/{categoryId}` | Public | Paginated, whitelist-sorted product catalog, category filter, and product details |
| **Products** | `POST / PUT / DELETE /api/products/**` | `ADMIN` | Create, update, or delete catalog products and image galleries |
| **Cart** | `GET / POST / PUT / DELETE /api/cart/**` | Public / Auth | Manage guest (`X-Cart-Token`) or authenticated shopping cart |
| **Orders** | `POST /api/orders/checkout` | Public / Auth | Atomically reserve stock and create a `PENDING` order |
| **Orders** | `GET /api/orders/{trackingNumber}` | Public / Auth | Track order status (masks guest PII for non-admin callers) |
| **Orders** | `GET /api/orders/my-orders` | Authenticated | Paginated order history for the logged-in customer |
| **Orders** | `GET /api/orders?customerEmail=...` | `ADMIN` | Search all orders by customer email |
| **Orders** | `PATCH /api/orders/{trackingNumber}/status` | `ADMIN` | Transition order status (`CONFIRMED`, `SHIPPED`, `DELIVERED`, `CANCELLED`) |
| **Payments** | `POST /api/payments/orders/{trackingNumber}` | Public / Auth | Process payment (cards ending in `0000` decline; others approve) |
| **Observability** | `GET /actuator/health` | Public | Container liveness and readiness probe |
| **Observability** | `GET /actuator/prometheus` | `ADMIN` | Prometheus metrics scrape endpoint |

---

## Architecture

### Request Flow & Package Structure

Incoming requests pass through `RateLimitingFilter` and `JwtAuthenticationFilter` before reaching the layered domain core (`controller` -> `service` -> `repository`):

```text
com.ecommerce.api
├── controller     # Thin REST endpoints: input validation, principal/header extraction, HTTP responses
├── service        # Transactional business logic, atomic checkout, payment simulator, CartResolver
├── repository     # Spring Data JPA repositories & conditional SQL stock updates
├── entity         # JPA domain entities with optimistic locking (@Version) and encapsulated state
├── dto            # Request records and immutable response DTOs
├── security       # Stateless JWT filter, Caffeine token-bucket rate limiter, IDOR policy, JSON error handlers
├── event          # OrderPlacedEvent & @TransactionalEventListener(phase = AFTER_COMMIT) async handlers
├── scheduler      # PendingOrderExpiryJob (30 min TTL) & GuestCartCleanupJob (30-day inactivity TTL)
├── config         # Async executor, Caffeine cache, OpenAPI, and scheduling configuration
├── bootstrap      # Idempotent startup seeding (DataSeeder) for accounts and supermarket catalog
├── exception      # Domain exceptions and unified GlobalExceptionHandler
├── constant       # Centralized security, payment, money, cache, and Micrometer metric constants
└── util           # Email normalization, bounded Pageable sanitization, and tracking/transaction ID generators

```

### Architectural Highlights

* **Stateless JWT & RBAC**: Role separation (`ROLE_CUSTOMER` vs. `ROLE_ADMIN`), route-level authorization, IDOR ownership checks, and HMAC-SHA256 password peppering before BCrypt.
* **Atomic Inventory & Optimistic Locking**: Conditional SQL stock decrements (`UPDATE ... WHERE stock_quantity >= :qty`) paired with JPA `@Version` prevent overselling under concurrent load.
* **Post-Commit Domain Events**: `OrderPlacedEvent` listeners execute asynchronously only after transaction commit (`AFTER_COMMIT`) on a bounded `ThreadPoolTaskExecutor`.
* **Rate Limiting & Lockout**: Caffeine-backed per-IP Token-Bucket rate limiting (`HTTP 429`) across auth, checkout, payment, and cart endpoints, plus `email + IP` login lockout.
* **Observability**: Micrometer business counters (`ecommerce.orders.*`, `ecommerce.payments.processed`), payment latency timer, and Prometheus metrics at `/actuator/prometheus`.
* **Resilient Payments & Scheduled Cleanup**: 5-decline auto-cancellation with stock restoration, automatic `REFUNDED` status on paid order cancellation, 30-minute `PENDING` order expiry, and 30-day inactive guest cart cleanup.
* **Caching & Containerization**: 2-minute Caffeine product cache with transactional eviction, non-root multi-stage Docker build, and 61 integration/service tests verified by GitHub Actions CI.

---

## Design Decisions

* **Inventory & Payment Concurrency**: Stock is decremented using a single conditional query (`UPDATE ... WHERE stock_quantity >= :qty`) alongside `@Version`, ensuring concurrent checkouts never oversell and losing requests receive a clean `409 Conflict` (`Insufficient stock`). Duplicate concurrent checkouts on the same cart token and duplicate concurrent payment requests on the same pending order are guarded via optimistic locking and unique database constraints (verified by `ConcurrencyIntegrationTest`).
* **IDOR & Guest Order Protection**: Orders belonging to registered users return `404 Not Found` (rather than `403 Forbidden`) to non-owners, preventing tracking number enumeration. Public tracking lookups (`GET /api/orders/{trackingNumber}`) on unlinked guest orders return order status and line items while masking personally identifiable information (`customerName`, `customerEmail`, and `shippingAddress` are returned as `null`) for non-admin callers. Email-based order search (`GET /api/orders?customerEmail=...`) is restricted exclusively to `ROLE_ADMIN` so newly registered accounts cannot access historical guest orders sharing the same email address.
* **Payment Failures & Order Expiry**: A declined card keeps the order `PENDING` so the customer can retry with another card; on the 5th consecutive failure, the order is automatically cancelled and inventory is restored. Unpaid `PENDING` orders expire after 30 minutes via `PendingOrderExpiryJob` using `cancelIfPending` so an order paid concurrently is never cancelled.
* **Lazy Guest Carts**: Guest carts are created in the database only when the first item is added (`GET /api/cart` never inserts or updates a database row). Every cart mutation (`add` / `update` / `remove` / `clear`) calls `markActive()` so `GuestCartCleanupJob` only purges genuinely abandoned carts inactive for over 30 days.
* **Transactional Integrity of Metrics & Events**: Business counters and asynchronous `OrderPlacedEvent` listeners execute only after database transaction commit (`afterCommit` / `AFTER_COMMIT`), preventing ghost metrics or emails on rolled-back transactions.

---

## Known Limitations

* **Simulated Payment Gateway**: Payment processing is handled by an internal simulator. `PAYPAL`, `CASH_ON_DELIVERY`, and any valid card number (passing Luhn and expiry checks) are auto-approved; **card numbers ending in `0000` are intentionally declined** to support testing and demos of payment retries and 5-strike auto-cancellation. Cancelling a `CONFIRMED` paid order marks the payment `REFUNDED` without calling an external processor.
* **Prometheus Scrape Authentication**: `/actuator/prometheus` is restricted to `ROLE_ADMIN` and requires a user JWT whose expiration is 24 hours, so a live Prometheus scraper cannot scrape it continuously without token rotation or a dedicated internal management port.
* **Schema Management & Single-Instance State**: Production configuration defaults to `spring.jpa.hibernate.ddl-auto=validate`, while `docker-compose.yml`, the `local` profile, and `src/test/resources/application.properties` use `update` to bootstrap the schema on first startup rather than versioned Flyway/Liquibase migrations. Rate limiter buckets and `@Scheduled` jobs run in-memory/per-node and would require Redis and ShedLock for horizontal multi-instance scaling.

---

## Tech Stack

| Layer | Technology |
| --- | --- |
| **Language & Platform** | Java 21 (LTS) |
| **Framework** | Spring Boot 4.1.2 (Web, Security, Data JPA, Validation, Cache, Actuator) |
| **Security & Cryptography** | Spring Security (Boot 4.1.2), JJWT 0.12.6, BCrypt + Global HMAC-SHA256 Pepper |
| **Database & ORM** | PostgreSQL 16, Hibernate 7, HikariCP Connection Pool |
| **Caching, Concurrency & Jobs** | Caffeine Cache, `ThreadPoolTaskExecutor`, Spring `@Scheduled`, Domain Events |
| **Observability** | Micrometer, Prometheus Metrics Registry, Spring Boot Actuator |
| **API Documentation** | OpenAPI 3.1 / Swagger UI (`springdoc-openapi` 3.2.0) |
| **Containerization** | Docker (Multi-stage build, Alpine JRE 21), Docker Compose |
| **Testing** | JUnit 5, MockMvc, AssertJ, Spring Boot TestContext (61 tests) |
| **CI/CD** | GitHub Actions Pipeline |

---

## Future Enhancements

* **Selective Item Checkout (Partial Cart Checkout)**: Allow customers to select specific cart items (`selectedProductIds`) for checkout while keeping unselected items in the active cart.
* **User Profile & Account Management (`UserController`)**: Endpoints for authenticated users to manage their profile and password (`/api/users/me`), plus admin endpoints to activate or deactivate accounts using the existing `User.active` domain state.
* **Refresh Token Rotation**: Short-lived JWT access tokens paired with revocable refresh tokens for extended session security.
