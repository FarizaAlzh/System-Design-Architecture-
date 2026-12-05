-- SIS #4: table for event ids that were already applied (idempotent consumer).
CREATE TABLE IF NOT EXISTS processed_event (
  event_id   text PRIMARY KEY,
  created_at timestamptz NOT NULL DEFAULT now()
);
