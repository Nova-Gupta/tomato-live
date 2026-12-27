# Tomato Live

Order dispatch and live tracking backend. Java 21, Spring Boot, PostgreSQL, Redis.

**Live:** https://tomato-live-qqz9.onrender.com — API docs: https://tomato-live-qqz9.onrender.com/docs

## Run

    docker compose up --build

API docs: http://localhost:8080/docs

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
