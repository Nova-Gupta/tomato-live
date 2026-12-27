# Architecture

## Component flow

```mermaid
flowchart LR
    subgraph HTTP["HTTP layer"]
        AC[AuthController]
        OC[OrderController]
        PC[PaymentController]
        RC[RiderController]
        TC[TrackingController]
        SC[SupportController]
    end

    subgraph Core["Core services"]
        OS[OrderService]
        DS[DispatchService]
        LS[LocationService]
        TS[TrackingService]
        ET[EtaService]
        LLM[LlmClient]
    end

    subgraph Infra["Infrastructure"]
        PG[(PostgreSQL)]
        RQ[(Redis: dispatch queue)]
        RG[(Redis: GEO + seen)]
        DW[DispatchWorker\n@Scheduled 200 ms]
    end

    OC --> OS --> PG
    PC --> PG
    RC --> LS --> RG
    RC --> DS --> PG
    DS --> RQ
    TC --> TS
    SC --> LLM
    SC --> PG
    DW --> RQ
    DW --> DS
    TS -->|SSE fan-out| TC
    OS -->|OrderChanged event| TS
    LS -->|RiderLocationUpdated event| TS
```

## Request sequence: order lifecycle

```mermaid
sequenceDiagram
    participant C as Customer
    participant P as Payment provider
    participant R as Restaurant
    participant D as Rider
    participant App

    C->>App: POST /api/orders (Idempotency-Key)
    App->>App: idempotency check + compute total
    App-->>C: order {id, status:PLACED, payment_status:PENDING}

    P->>App: POST /api/payments/webhook (X-Signature)
    App->>App: HMAC-SHA256 verify (5 min tolerance)
    App->>App: insert payment_events (idempotent)
    App-->>P: {received:true}

    R->>App: POST /api/orders/{id}/status {ACCEPTED}
    App->>App: check payment_status = PAID; reject 409 if not
    App-->>R: order {status:ACCEPTED}

    R->>App: POST /api/orders/{id}/status {READY}
    App->>App: enqueue orderId in Redis sorted set

    loop DispatchWorker (every 200 ms)
        App->>App: ZPOPMIN due jobs
        App->>App: GEOSEARCH riders within radius
        App->>App: SELECT…FOR UPDATE order then rider row
        App->>App: INSERT offer (expires in 30 s)
    end

    C->>App: GET /api/orders/{id}/track (SSE)
    App-->>C: event:status {READY, eta_seconds}

    D->>App: GET /api/riders/{id}/offers
    App-->>D: [{offer_id, order_id}]
    D->>App: POST /api/riders/{id}/offers/{offerId}/accept
    App-->>D: {status:ACCEPTED}
    App-->>C: event:status {rider_id, rider_location, eta_seconds}

    D->>App: POST /api/orders/{id}/status {PICKED_UP}
    App-->>C: event:status {PICKED_UP}
    D->>App: POST /api/orders/{id}/status {DELIVERED}
    App-->>C: event:status {DELIVERED} — SSE closed
```

## Data model

```mermaid
erDiagram
    users {
        text id PK
        text role
        text email
        text password_hash
        text name
        float lat
        float lng
        int capacity
        timestamptz created_at
    }
    orders {
        text id PK
        text customer_id FK
        text restaurant_id FK
        text rider_id FK
        text status
        text payment_status
        numeric total
        text items
        float drop_lat
        float drop_lng
        text cancel_reason
        timestamptz created_at
    }
    order_events {
        bigserial id PK
        text order_id FK
        text event
        timestamptz at
    }
    idempotency_keys {
        text customer_id PK
        text idem_key PK
        text request_hash
        text order_id
    }
    offers {
        text id PK
        text order_id FK
        text rider_id FK
        text status
        timestamptz expires_at
        timestamptz created_at
    }
    payment_events {
        text id PK
        text order_id
        timestamptz received_at
    }

    users ||--o{ orders : "places (customer)"
    users ||--o{ orders : "owns (restaurant)"
    users ||--o{ orders : "carries (rider)"
    orders ||--o{ order_events : "has"
    orders ||--o{ offers : "has"
    users ||--o{ offers : "receives"
```

**Partial unique indexes on `offers`:**

| Index | Constraint |
|---|---|
| `offers_one_pending` | At most one `PENDING` offer per order at any time |
| `offers_one_accepted` | At most one `ACCEPTED` offer (= one rider) per order |

These enforce assignment uniqueness at the database level, so a race between two dispatch workers cannot double-assign.

## Redis keys

| Key | Type | Purpose |
|---|---|---|
| `dispatch:queue` | Sorted set | Delayed dispatch queue; score = epoch-ms when due |
| `riders:geo` | Geo (sorted set) | Current rider positions for `GEOSEARCH` |
| `riders:seen` | Sorted set | Last-ping epoch-ms; riders not seen in 60 s are removed from `riders:geo` |

## Trade-offs

**What works well**

- **Race safety without application-level locks.** Assignment transactions lock the order row first and the rider row second, always in the same order. Combined with the partial unique indexes on `offers`, two workers racing to assign the same order or over-fill a rider's capacity will produce one winner and one clean rollback — no double delivery, no over-capacity rider.
- **Idempotency at two layers.** Order creation uses an `idempotency_keys` table (one row per customer+key pair) inserted with `ON CONFLICT DO NOTHING`. Payment webhooks use a `payment_events` table the same way. Both are safe under retries and concurrent duplicates without application-level locking.
- **Dispatch decoupled from HTTP.** The dispatch worker runs on a 200 ms scheduler, reads a Redis sorted set, and re-queues on failure. An HTTP request never waits for dispatch. A sweeper re-queues orders whose queue entry was lost (e.g., process crash).

**Known limitations**

- **Single instance only.** SSE subscribers are stored in a `ConcurrentHashMap` in the JVM heap. A second instance cannot see another instance's subscribers. Horizontal scaling would require a pub/sub bus (e.g., Redis pub/sub) to fan events across instances.
- **Straight-line ETA.** ETA is computed as straight-line distance at 20 km/h plus 15 minutes of prep. It does not use a routing API and does not account for traffic.
- **No batching.** The dispatcher offers one order to one rider at a time. Combining nearby orders into one delivery run is not implemented.
- **No surge pricing.** Prices are set by the customer at order-creation time and are not adjusted for demand.
