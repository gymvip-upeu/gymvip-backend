CREATE TABLE company_fiscal_checks (
    id UUID PRIMARY KEY,
    request_id UUID NOT NULL REFERENCES organization_requests(id),
    ruc VARCHAR(11) NOT NULL,
    result_code VARCHAR(50) NOT NULL,
    source VARCHAR(40) NOT NULL,
    business_name VARCHAR(300),
    fiscal_status VARCHAR(60),
    fiscal_condition VARCHAR(60),
    address TEXT,
    checked_at TIMESTAMPTZ NOT NULL,
    checked_by UUID NOT NULL REFERENCES accounts(id)
);
CREATE INDEX company_fiscal_history_idx ON company_fiscal_checks(request_id, checked_at DESC);
