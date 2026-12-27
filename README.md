# Tomato Live

Order dispatch and live tracking backend. Java 21, Spring Boot, PostgreSQL, Redis.

**Live:** https://tomato-live-qqz9.onrender.com — API docs: https://tomato-live-qqz9.onrender.com/docs

## Setup

Requirements: Java 21, Docker.

    git clone https://github.com/Nova-Gupta/tomato-live.git
    cd tomato-live
    docker compose up --build

The app starts on http://localhost:8080. Copy `.env.example` to `.env` to override any defaults.

API docs: http://localhost:8080/docs

## Demo accounts (live app)

These accounts are registered on the live deployment and can be used to try the API:

| Role | Email | Password |
|---|---|---|
| customer | demo_customer@example.com | Demo1234 |
| restaurant | demo_restaurant@example.com | Demo1234 |
| rider | demo_rider@example.com | Demo1234 |

Log in with `POST /api/auth/login` `{"email":"...","password":"..."}` to get a token.

## Feature status

| Feature | Status |
|---|---|
| JWT auth, roles (customer / restaurant / rider / admin) | Done |
| Rate limiting (300 req / 10 s per IP) | Done |
| Order state machine with idempotent creation | Done |
| Payment-before-ACCEPTED enforcement | Done |
| Signed payment webhook (HMAC-SHA256, idempotent) | Done |
| Rider location via Redis GEO | Done |
| Async dispatch queue (Redis sorted set, race-safe) | Done |
| SSE live tracking with ETA | Done |
| Support assistant (rule-based; LLM if configured) | Done |
| Race-condition integration tests | Done |
| 200-order simulator | Done |
| Web frontend (live demo, Leaflet map, SSE tracking, support) | Done |
| Order batching (combine nearby deliveries) | Not done |
| Surge pricing | Not done |

## Settings (environment variables)

| Name | Purpose | Default |
|---|---|---|
| `DATABASE_URL` or `JDBC_URL`, `DB_USER`, `DB_PASSWORD` | PostgreSQL | local `tomato` database |
| `REDIS_URL` | Redis | `redis://localhost:6379` |
| `JWT_SECRET` | Token signing key, at least 32 characters | random on each start |
| `PAYMENT_WEBHOOK_SECRET` | Webhook HMAC key | `whsec_aiopen_r2_test` |
| `EVAL_ENABLED` | Enables `POST /api/eval/actors` | `false` |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | Creates an admin at startup | none |
| `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL` | Any OpenAI-compatible chat API with tool calling | unset: answers are built from data by rules |

## Modules

`auth` JWT, roles, rate limit. `orders` state machine, idempotent creation. `payments` signed webhook.
`riders` locations (Redis GEO). `dispatch` queue and worker. `tracking` SSE and ETA. `support` assistant and delay reasons.

## Order flow

**Payment must succeed before a restaurant can mark an order ACCEPTED.**
The full sequence is:

```
# 1. Customer places order (status: PLACED, payment_status: PENDING)
POST /api/orders
Authorization: Bearer <customer-token>
Idempotency-Key: <uuid>
{"restaurant_id":"<id>","items":[{"name":"Thali","quantity":1,"price":150}],"delivery":{"lat":0,"lng":0}}

# 2. Payment provider fires signed webhook (payment_status → PAID)
POST /api/payments/webhook
X-Signature: t=<unix-seconds>,v1=<hex-hmac-sha256(secret,"<t>.<body>")>
{"id":"<event-id>","type":"payment.succeeded","data":{"order_id":"<id>","amount":150}}

# 3. Restaurant accepts the order (PLACED → ACCEPTED; blocked until PAID)
POST /api/orders/<id>/status
Authorization: Bearer <restaurant-token>
{"status":"ACCEPTED"}

# 4. Restaurant marks food ready (ACCEPTED → READY); dispatch worker offers to nearest rider
POST /api/orders/<id>/status   {"status":"READY"}

# 5. Rider polls for offers, then accepts
GET  /api/riders/<id>/offers
POST /api/riders/<id>/offers/<offer-id>/accept

# 6. Rider marks picked up and delivered
POST /api/orders/<id>/status   {"status":"PICKED_UP"}
POST /api/orders/<id>/status   {"status":"DELIVERED"}
```

Attempting step 3 before step 2 returns `409 PAYMENT_REQUIRED`.

## Other requests

- Register: `POST /api/auth/register` `{email, password, role, name, lat, lng, capacity}`; login: `POST /api/auth/login`
- Change status: `{"status": "ACCEPTED"}`
- Location: `{"lat": 0, "lng": 0}`
- Support: `{"question": "where is my order?", "order_id": "optional"}`; ops: `GET /api/support/delays` (admin)

## Tracking

`GET /api/orders/{id}/track` (SSE). Send the bearer token, or `?token=` from a browser.
Events: `status`, `location`, `eta`, each with status, rider location and `eta_seconds`.

## Design

- **Dispatch** runs from a delayed queue (Redis sorted set), never inside an HTTP request. A sweeper re-queues lost jobs.
- **Races:** assignment locks the order row, then the rider row. Pending offers count toward capacity.
  Unique indexes allow one pending and one accepted offer per order.
- **ETA** is an estimate: straight-line distance at 20 km/h and 15 minutes of preparation.
- **Single instance:** SSE subscribers are held in memory.

## Cancellation

Customer: while `PLACED`. Restaurant: before `PICKED_UP`. Admin: any time before `DELIVERED`.
A paid order that is cancelled is marked `REFUND_DUE`.

## Tests and simulator

The tests **empty** the database and Redis they connect to.

    docker compose up -d db redis
    mvn test
    docker compose up --build -d && java simulator/Simulator.java

## AI usage

- **Claude (claude.ai chat)** wrote the first version of the code: all Java source files, `schema.sql`, `Dockerfile`, and `docker-compose.yml`, in a single prompt session against the problem spec.
- **Claude Code (this CLI)** built the project (`mvn package`), ran the test suite, fixed the Windows timezone issue in the Maven Surefire config, ran and verified the full HTTP flow end-to-end against both a local instance and the live deployment, ran the simulator, and wrote `ARCHITECTURE.md`, `.env.example`, and the documentation sections in this README.
- **Developer** specified the requirements and evaluation criteria, set up the GitHub repository, deployed the app on Render.com, and configured the production environment variables.
