# Enterprise E-Commerce RESTful API

[![CI](https://github.com/FathiMurad/ecommerce-api/actions/workflows/ci.yml/badge.svg)](https://github.com/FathiMurad/ecommerce-api/actions/workflows/ci.yml)
[![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.1.2-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Docker](https://img.shields.io/badge/Docker_Compose-Enabled-2496ED?logo=docker&logoColor=white)](https://www.docker.com/)
[![Prometheus](https://img.shields.io/badge/Prometheus-Metrics-E6522C?logo=prometheus&logoColor=white)](https://prometheus.io/)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

A production-minded, secure, and containerized backend REST API for an enterprise supermarket e-commerce platform built with **Spring Boot 4.1.2**, **Java 21**, **Spring Security (Stateless JWT)**, **Hibernate / Spring Data JPA**, and **PostgreSQL**.

---

## Architectural Highlights

- **Stateless Authentication & RBAC**: JWT-based authentication featuring role separation (`ROLE_CUSTOMER` vs. `ROLE_ADMIN`), route-level authorization, IDOR ownership enforcement, and HMAC-SHA256 password pepper hashing.
- **Transactional Consistency & Atomic Inventory Control**: Atomic checkout workflows enforcing conditional SQL stock decrements (`UPDATE ... WHERE stock_quantity >= :qty`) combined with JPA optimistic locking (`@Version`), purchase price snapshots, and automated cart clearance.
- **Asynchronous Domain Events**: Decoupled order event processing via `@TransactionalEventListener(phase = AFTER_COMMIT)` backed by a dedicated bounded `ThreadPoolTaskExecutor`.
- **Brute-Force & DoS Mitigation**: Thread-safe Caffeine-backed Token-Bucket rate limiting filter isolating client IP addresses (`getRemoteAddr()`) across authentication, checkout, payment, and all cart endpoints (`HTTP 429 Too Many Requests`), paired with `email + IP` scoped login lockout to prevent remote account-lockout DoS.
- **Observability & Metrics**: Micrometer & Spring Boot Actuator integration exposing Prometheus metrics (`/actuator/prometheus`, restricted to `ROLE_ADMIN`), post-commit business counters (`ecommerce.orders.created`, `ecommerce.orders.confirmed`, `ecommerce.orders.cancelled`, `ecommerce.payments.processed`), and payment latency timers (`ecommerce.payment.processing.time`).
- **Resilient Payment & Lifecycle Management**: Single payment record per order with Luhn and expiry validation, automatic order cancellation and stock restoration after 5 consecutive payment declines, scheduled expiration of unpaid `PENDING` orders after 30 minutes (`PendingOrderExpiryJob`), and automatic `REFUNDED` transition when a paid order is cancelled.
- **Caching & Lazy Guest Cart Lifecycle**: Caffeine product catalog cache (2-minute TTL with immediate eviction on checkout, cancellation, or product updates) and lazy guest cart persistence with explicit mutation activity timestamps (`markActive()`) and daily cleanup of carts inactive for over 30 days (`GuestCartCleanupJob`).
- **Containerized Infrastructure**: Multi-stage Docker build running under an unprivileged user (`appuser`), orchestrated alongside PostgreSQL with automated health checks.
- **Automated Quality Gate**: 61 automated integration and service tests using `MockMvc` against a live PostgreSQL instance, verified via GitHub Actions CI.

---

## Design Decisions

- **Inventory & Payment Concurrency**: Stock is decremented using a single conditional query (`UPDATE ... WHERE stock_quantity >= :qty`) alongside `@Version`, ensuring concurrent checkouts never oversell and losing requests receive a clean `409 Conflict` (`Insufficient stock`). Duplicate concurrent checkouts on the same cart token and duplicate concurrent payment requests on the same pending order are both guarded via optimistic locking and unique database constraints. Verified by `ConcurrencyIntegrationTest`.
- **IDOR & Guest Order Protection**: Orders belonging to registered users return `404 Not Found` (rather than `403 Forbidden`) to non-owners, preventing tracking number enumeration. Public tracking lookups (`GET /api/orders/{trackingNumber}`) on unlinked guest orders return order status and line items while masking personally identifiable information (`customerName`, `customerEmail`, and `shippingAddress` are returned as `null`) for non-admin callers. Email-based order search (`GET /api/orders?customerEmail=...`) is restricted exclusively to `ROLE_ADMIN` so newly registered accounts cannot access historical guest orders sharing the same email address.
- **Payment Failures & Order Expiry**: A declined card keeps the order `PENDING` so the customer can retry with another card; on the 5th consecutive failure, the order is automatically cancelled and inventory is restored. Unpaid `PENDING` orders expire after 30 minutes via `PendingOrderExpiryJob` using `cancelIfPending` so an order paid concurrently is never cancelled.
- **Lazy Guest Carts**: Guest carts are created in the database only when the first item is added (`GET /api/cart` never inserts or updates a database row). Every cart mutation (`add` / `update` / `remove` / `clear`) calls `markActive()` so `GuestCartCleanupJob` only purges genuinely abandoned carts inactive for over 30 days.
- **Transactional Integrity of Metrics & Events**: Business counters and asynchronous `OrderPlacedEvent` listeners execute only after database transaction commit (`afterCommit` / `AFTER_COMMIT`), preventing ghost metrics or emails on rolled-back transactions.

---

## Known Limitations

- **Simulated Payment Gateway**: Payment processing is an internal simulator (`PAYPAL` and `CASH_ON_DELIVERY` are auto-approved; cancelling a `CONFIRMED` paid order marks the payment `REFUNDED` without calling an external processor).
- **Schema Management**: Production configuration defaults to `spring.jpa.hibernate.ddl-auto=validate`, while `docker-compose.yml`, `local`, and `test` profiles use `update` to bootstrap the schema on first startup, rather than versioned Flyway/Liquibase migrations.
- **Single-Instance State**: Rate limiter buckets and `@Scheduled` jobs run in-memory/per-node; multi-instance horizontal scaling would require distributed rate limiting (e.g., Redis) and distributed scheduler locks (e.g., ShedLock).


---

## Future Enhancements

To keep the core architecture focused and thoroughly tested, the following features are scoped for future iterations:

- **Selective Item Checkout (Partial Cart Checkout)**: Allow customers to select specific cart items for checkout (`selectedProductIds`) rather than converting the entire active cart in a single order, keeping unselected items intact for later purchase.
- **User Profile & Account Management (`UserController`)**: Endpoints for authenticated users to view and update profile details (`GET /api/users/me`, `PATCH /api/users/me`), change passwords (`PATCH /api/users/me/password`), and administrative endpoints to activate or deactivate user accounts using the existing `active` field.
- **Product Ratings & Sales Metrics**: Verified buyer reviews, star-rating aggregation, and total purchase count tracking per product (updated asynchronously via `OrderPlacedEvent`) to support popularity sorting and social proof.
- **Advanced Catalog Search & Filtering**: Multi-criteria filtering (price range, stock availability, keyword search) implemented cleanly with Spring Data JPA `Specification`.
- **Refresh Token Rotation**: Short-lived JWT access tokens paired with revocable refresh tokens for extended session security.

---

## Tech Stack

| Layer | Technology |
| :--- | :--- |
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

## Domain Model & Architecture
