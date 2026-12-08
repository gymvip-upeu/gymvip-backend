CREATE TABLE loyalty_benefit_appointments (
    id UUID PRIMARY KEY, request_id UUID NOT NULL UNIQUE REFERENCES loyalty_benefit_requests(id),
    organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    client_id UUID NOT NULL REFERENCES clients(id), responsible_account_id UUID NOT NULL REFERENCES accounts(id),
    responsible_name VARCHAR(241) NOT NULL, starts_at_utc TIMESTAMP NOT NULL, ends_at_utc TIMESTAMP NOT NULL,
    status VARCHAR(12) NOT NULL CHECK(status IN ('SCHEDULED','COMPLETED','CANCELLED')),
    revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0),
    CHECK(ends_at_utc>starts_at_utc AND EXTRACT(EPOCH FROM ends_at_utc-starts_at_utc) BETWEEN 900 AND 10800),
    updated_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')
);
CREATE INDEX idx_benefit_agenda ON loyalty_benefit_appointments(organization_id,branch_id,starts_at_utc,id);
CREATE INDEX idx_benefit_agenda_responsible ON loyalty_benefit_appointments(responsible_account_id,starts_at_utc,ends_at_utc) WHERE status='SCHEDULED';
CREATE INDEX idx_benefit_agenda_member ON loyalty_benefit_appointments(client_id,starts_at_utc,ends_at_utc) WHERE status='SCHEDULED';
CREATE TABLE loyalty_benefit_appointment_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id), request_id UUID NOT NULL, payload_hash VARCHAR(64) NOT NULL,
    organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    benefit_request_id UUID NOT NULL REFERENCES loyalty_benefit_requests(id), result_id UUID, result_revision INTEGER,
    PRIMARY KEY(actor_account_id,request_id), CHECK((result_id IS NULL)=(result_revision IS NULL))
);
CREATE TABLE loyalty_benefit_appointment_events (
    id UUID PRIMARY KEY, appointment_id UUID NOT NULL REFERENCES loyalty_benefit_appointments(id), revision INTEGER NOT NULL CHECK(revision>=0),
    action VARCHAR(15) NOT NULL, reason VARCHAR(300) NOT NULL, snapshot JSONB NOT NULL,
    actor_account_id UUID NOT NULL REFERENCES accounts(id), recorded_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    UNIQUE(appointment_id,revision)
);
CREATE TRIGGER preserve_benefit_appointment_history BEFORE UPDATE OR DELETE ON loyalty_benefit_appointment_events
    FOR EACH ROW EXECUTE FUNCTION preserve_loyalty_benefit_event();
CREATE TABLE loyalty_benefit_notices (
    id UUID PRIMARY KEY, request_id UUID NOT NULL REFERENCES loyalty_benefit_requests(id),
    source_kind VARCHAR(12) NOT NULL CHECK(source_kind IN ('REQUEST','APPOINTMENT')), source_id UUID NOT NULL,
    source_revision INTEGER NOT NULL CHECK(source_revision>=0),
    organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    target_kind VARCHAR(12) NOT NULL CHECK(target_kind IN ('MEMBER','OPERATIONS','ASSIGNEE')),
    target_account_id UUID REFERENCES accounts(id), title VARCHAR(100) NOT NULL, message VARCHAR(500) NOT NULL,
    created_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    CHECK((target_kind='OPERATIONS')=(target_account_id IS NULL)),
    UNIQUE NULLS NOT DISTINCT(source_kind,source_id,source_revision,target_kind,target_account_id)
);
CREATE INDEX idx_benefit_notice_scope ON loyalty_benefit_notices(organization_id,branch_id,created_at_utc,id);
CREATE INDEX idx_benefit_notice_account ON loyalty_benefit_notices(target_account_id,created_at_utc,id);
CREATE TABLE loyalty_benefit_notice_reads (
    notice_id UUID NOT NULL REFERENCES loyalty_benefit_notices(id), account_id UUID NOT NULL REFERENCES accounts(id),
    read_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'), archived_at_utc TIMESTAMP,
    PRIMARY KEY(notice_id,account_id)
);
