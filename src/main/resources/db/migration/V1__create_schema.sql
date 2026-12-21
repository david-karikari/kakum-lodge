 -- Kakum Lodge schema. The database itself enforces the booking rules that must hold under concurrency and
-- across application instances; the services check the same rules first to give friendly error messages.

-- Needed by the exclusion constraint below. btree_gist is a trusted extension, so the role that owns the
-- database can create it; no superuser step is needed.
CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE cabin (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name         VARCHAR(100)  NOT NULL,
    sleeps       INTEGER       NOT NULL CHECK (sleeps >= 1),
    nightly_rate NUMERIC(9, 2) NOT NULL CHECK (nightly_rate > 0)
);

-- Active bookings only. A cancelled booking is deleted here and lives on in booking_event.
CREATE TABLE booking (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    cabin_id    BIGINT         NOT NULL REFERENCES cabin (id),
    check_in    DATE           NOT NULL,
    check_out   DATE           NOT NULL,
    guests      INTEGER        NOT NULL CHECK (guests >= 1),
    guest_name  VARCHAR(100)   NOT NULL,
    phone       VARCHAR(30)    NOT NULL,
    total_price NUMERIC(14, 2) NOT NULL,
    CONSTRAINT booking_check_out_after_check_in CHECK (check_out > check_in),
    -- No two bookings of one cabin may share a night. Stays are half-open [check_in, check_out), so
    -- back-to-back stays are allowed. This is the last line of defence against double booking.
    CONSTRAINT booking_no_overlap EXCLUDE USING gist (cabin_id WITH =, daterange(check_in, check_out, '[)') WITH &&)
);
CREATE INDEX booking_cabin_idx ON booking (cabin_id, id);

-- Append-only history. No foreign key to booking: a cancelled booking's row is gone, its history stays.
CREATE TABLE booking_event (
    event_id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    booking_id      BIGINT      NOT NULL,
    type            VARCHAR(16) NOT NULL CHECK (type IN ('CREATED', 'UPDATED', 'CANCELLED')),
    occurred_at     TIMESTAMPTZ NOT NULL,
    before_snapshot JSONB,
    after_snapshot  JSONB,
    CHECK (before_snapshot IS NOT NULL OR after_snapshot IS NOT NULL)
);
CREATE INDEX booking_event_booking_idx ON booking_event (booking_id, event_id);

-- Successful creations by Idempotency-Key. A row is written in the same transaction as the booking it
-- describes, so a failed or rolled-back creation never leaves a key behind.
CREATE TABLE idempotency_key (
    idempotency_key VARCHAR(255) PRIMARY KEY,
    request         JSONB       NOT NULL,
    response        JSONB       NOT NULL,
    stored_at       TIMESTAMPTZ NOT NULL
);
CREATE INDEX idempotency_key_stored_at_idx ON idempotency_key (stored_at);
