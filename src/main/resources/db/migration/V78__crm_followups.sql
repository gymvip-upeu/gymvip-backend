CREATE TABLE crm_followups (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id),
    branch_id UUID NOT NULL REFERENCES branches(id),
    client_id UUID NOT NULL REFERENCES clients(id),
    owner_account_id UUID NOT NULL REFERENCES accounts(id),
    owner_label VARCHAR(241) NOT NULL,
    category VARCHAR(20) NOT NULL CHECK(category IN ('RENEWAL','ATTENDANCE','GENERAL')),
    title VARCHAR(140) NOT NULL CHECK(length(trim(title))>=8),
    due_date DATE NOT NULL,
    status VARCHAR(12) NOT NULL CHECK(status IN ('OPEN','DONE','CANCELLED')),
    revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0),
    created_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    updated_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')
);
CREATE UNIQUE INDEX ux_crm_open_followup ON crm_followups(organization_id,branch_id,client_id,category,due_date) WHERE status='OPEN';
CREATE INDEX idx_crm_scope_due ON crm_followups(organization_id,branch_id,status,due_date,id);
CREATE INDEX idx_crm_owner_due ON crm_followups(owner_account_id,status,due_date,id);
CREATE TABLE crm_followup_events (
    id UUID PRIMARY KEY,
    followup_id UUID NOT NULL REFERENCES crm_followups(id),
    action VARCHAR(12) NOT NULL CHECK(action IN ('CREATE','EDIT','DONE','CANCEL')),
    revision INTEGER NOT NULL CHECK(revision>=0),
    title VARCHAR(140) NOT NULL,
    category VARCHAR(20) NOT NULL,
    due_date DATE NOT NULL,
    status VARCHAR(12) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    recorded_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    UNIQUE(followup_id,revision)
);
CREATE TABLE crm_followup_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    followup_id UUID REFERENCES crm_followups(id),
    result_revision INTEGER,
    PRIMARY KEY(actor_account_id,request_id),
    CHECK((followup_id IS NULL AND result_revision IS NULL) OR (followup_id IS NOT NULL AND result_revision IS NOT NULL))
);
CREATE FUNCTION preserve_crm_followup_event() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'CRM events preserve their history'; END; $$;
CREATE TRIGGER preserve_crm_followup_event BEFORE UPDATE OR DELETE ON crm_followup_events
    FOR EACH ROW EXECUTE FUNCTION preserve_crm_followup_event();
