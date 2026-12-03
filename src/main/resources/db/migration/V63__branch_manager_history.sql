CREATE TABLE branch_manager_history (
    branch_id UUID NOT NULL REFERENCES branches(id),
    revision BIGINT NOT NULL CHECK (revision > 0),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    previous_manager_account_id UUID REFERENCES accounts(id),
    manager_account_id UUID NOT NULL REFERENCES accounts(id),
    assigned_by UUID NOT NULL REFERENCES accounts(id),
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (branch_id, revision)
);
