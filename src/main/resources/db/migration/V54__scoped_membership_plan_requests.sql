CREATE TABLE membership_plan_requests (
    id UUID PRIMARY KEY,
    client_id UUID NOT NULL REFERENCES clients(id),
    plan_id UUID NOT NULL REFERENCES plans(id),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    branch_id UUID NOT NULL REFERENCES branches(id),
    plan_name VARCHAR(120) NOT NULL,
    duration_days INTEGER NOT NULL,
    price_pen NUMERIC(12,2) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDIENTE'
        CHECK (status IN ('PENDIENTE','ATENDIDA','RECHAZADA')),
    requested_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_at TIMESTAMPTZ,
    reviewed_by VARCHAR(150),
    review_note VARCHAR(500)
);
CREATE UNIQUE INDEX uq_plan_request_pending ON membership_plan_requests(client_id) WHERE status='PENDIENTE';
CREATE INDEX idx_plan_requests_scope ON membership_plan_requests(organization_id,branch_id,status,requested_at);
