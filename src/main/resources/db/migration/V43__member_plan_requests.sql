CREATE TABLE IF NOT EXISTS membership_plan_requests (
    id UUID PRIMARY KEY,
    client_id UUID NOT NULL REFERENCES clients(id) ON DELETE CASCADE,
    plan_id UUID NOT NULL REFERENCES plans(id) ON DELETE RESTRICT,
    plan_name VARCHAR(120) NOT NULL,
    duration_days INTEGER NOT NULL CHECK (duration_days > 0),
    price_pen NUMERIC(12,2) NOT NULL CHECK (price_pen > 0),
    status VARCHAR(20) NOT NULL DEFAULT 'PENDIENTE'
        CHECK (status IN ('PENDIENTE', 'ATENDIDA', 'RECHAZADA', 'CANCELADA')),
    requested_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_at TIMESTAMPTZ,
    reviewed_by VARCHAR(150),
    review_note VARCHAR(500)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_membership_plan_request_pending_client
    ON membership_plan_requests (client_id)
    WHERE status = 'PENDIENTE';

CREATE INDEX IF NOT EXISTS idx_membership_plan_request_queue
    ON membership_plan_requests (status, requested_at, id);
