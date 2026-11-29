CREATE TABLE commission_collection_evidence (
    id UUID PRIMARY KEY,
    ledger_id UUID NOT NULL UNIQUE REFERENCES commission_ledger(id),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    request_id UUID NOT NULL UNIQUE,
    amount_pen NUMERIC(12,2) NOT NULL CHECK(amount_pen>=0),
    reference VARCHAR(150) NOT NULL,
    paid_at TIMESTAMPTZ NOT NULL,
    notes VARCHAR(2000),
    recorded_by UUID NOT NULL REFERENCES accounts(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX commission_collection_org_idx ON commission_collection_evidence(organization_id,paid_at DESC);
