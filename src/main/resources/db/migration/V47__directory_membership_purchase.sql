-- No guessing ownership of legacy catalog rows. Administrators review attribution.
ALTER TABLE plans ADD COLUMN organization_id UUID REFERENCES organizations(id);
CREATE INDEX plans_organization_status_idx ON plans(organization_id,status);
ALTER TABLE plans DROP CONSTRAINT IF EXISTS plans_name_key;
CREATE UNIQUE INDEX plans_organization_name_unique ON plans(organization_id,lower(name)) WHERE organization_id IS NOT NULL;

CREATE TABLE directory_membership_intents (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL UNIQUE,
    branch_id UUID NOT NULL REFERENCES branches(id),
    plan_id UUID NOT NULL REFERENCES plans(id),
    plan_version_id UUID NOT NULL REFERENCES plan_versions(id),
    conditions_snapshot TEXT,
    client_id UUID NOT NULL REFERENCES clients(id),
    payment_link_id UUID NOT NULL UNIQUE REFERENCES membership_payment_links(id),
    terms_version VARCHAR(30) NOT NULL,
    consented_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    activated_at TIMESTAMPTZ
);
CREATE INDEX directory_membership_account_idx ON directory_membership_intents(account_id,consented_at DESC);
CREATE UNIQUE INDEX directory_membership_account_unique ON directory_membership_intents(account_id);
