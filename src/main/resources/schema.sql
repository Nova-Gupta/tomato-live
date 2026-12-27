CREATE TABLE IF NOT EXISTS users (
  id text PRIMARY KEY,
  role text NOT NULL CHECK (role IN ('customer','restaurant','rider','admin')),
  email text UNIQUE,
  password_hash text,
  name text,
  lat double precision,
  lng double precision,
  capacity int NOT NULL DEFAULT 2 CHECK (capacity BETWEEN 1 AND 10),
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS orders (
  id text PRIMARY KEY,
  customer_id text NOT NULL REFERENCES users(id),
  restaurant_id text NOT NULL REFERENCES users(id),
  rider_id text REFERENCES users(id),
  status text NOT NULL CHECK (status IN ('PLACED','ACCEPTED','READY','PICKED_UP','DELIVERED','CANCELLED')),
  payment_status text NOT NULL DEFAULT 'PENDING',
  total numeric(12,2) NOT NULL,
  items text NOT NULL,
  drop_lat double precision NOT NULL,
  drop_lng double precision NOT NULL,
  cancel_reason text,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS orders_rider_active ON orders(rider_id) WHERE status IN ('READY','PICKED_UP');
CREATE INDEX IF NOT EXISTS orders_unassigned ON orders(status) WHERE status = 'READY' AND rider_id IS NULL;
CREATE TABLE IF NOT EXISTS order_events (
  id bigserial PRIMARY KEY,
  order_id text NOT NULL REFERENCES orders(id),
  event text NOT NULL,
  at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS order_events_order ON order_events(order_id, id);
CREATE TABLE IF NOT EXISTS idempotency_keys (
  customer_id text NOT NULL,
  idem_key text NOT NULL,
  request_hash text NOT NULL,
  order_id text NOT NULL,
  PRIMARY KEY (customer_id, idem_key)
);
CREATE TABLE IF NOT EXISTS offers (
  id text PRIMARY KEY,
  order_id text NOT NULL REFERENCES orders(id),
  rider_id text NOT NULL REFERENCES users(id),
  status text NOT NULL CHECK (status IN ('PENDING','ACCEPTED','EXPIRED','CANCELLED')),
  expires_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
-- database-level guarantees: one live offer and one accepted rider per order
CREATE UNIQUE INDEX IF NOT EXISTS offers_one_pending ON offers(order_id) WHERE status = 'PENDING';
CREATE UNIQUE INDEX IF NOT EXISTS offers_one_accepted ON offers(order_id) WHERE status = 'ACCEPTED';
CREATE INDEX IF NOT EXISTS offers_rider ON offers(rider_id, status);
CREATE TABLE IF NOT EXISTS payment_events (
  id text PRIMARY KEY,
  order_id text NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now()
);
