CREATE TABLE crm_campaign_preferences (
    client_id UUID NOT NULL REFERENCES clients(id),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    branch_id UUID NOT NULL REFERENCES branches(id),
    enabled BOOLEAN NOT NULL DEFAULT false,
    revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0),
    updated_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    PRIMARY KEY(client_id,organization_id,branch_id), CHECK(NOT enabled OR revision>0)
);
CREATE INDEX idx_crm_campaign_opt_in ON crm_campaign_preferences(organization_id,branch_id,client_id) WHERE enabled=true;
CREATE INDEX idx_crm_campaign_privacy_restriction ON client_changes(client_id) WHERE field_name='status' AND new_value LIKE 'INACTIVO!_EXPEDIENTE!_%' ESCAPE '!';
CREATE TABLE crm_campaign_consent_events (
    id UUID PRIMARY KEY, client_id UUID NOT NULL REFERENCES clients(id),
    organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    actor_account_id UUID NOT NULL REFERENCES accounts(id), enabled BOOLEAN NOT NULL,
    revision INTEGER NOT NULL CHECK(revision>0), policy_version VARCHAR(30) NOT NULL CHECK(policy_version='CRM_IN_APP_V1'),
    recorded_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    UNIQUE(client_id,organization_id,branch_id,revision)
);
CREATE TABLE crm_campaign_consent_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id), request_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL, client_id UUID NOT NULL REFERENCES clients(id), result_revision INTEGER CHECK(result_revision>0),
    PRIMARY KEY(actor_account_id,request_id)
);
CREATE TABLE crm_campaigns (
    id UUID PRIMARY KEY, organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    title VARCHAR(100) NOT NULL CHECK(length(trim(title))>=8), message VARCHAR(1000) NOT NULL CHECK(length(trim(message))>=10),
    segment VARCHAR(12) NOT NULL CHECK(segment IN ('ALL','LOYALTY')), expires_on DATE NOT NULL,
    status VARCHAR(12) NOT NULL CHECK(status IN ('DRAFT','PUBLISHED','CANCELLED')), revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0),
    recipient_count INTEGER NOT NULL DEFAULT 0 CHECK(recipient_count BETWEEN 0 AND 250),
    created_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    published_at_utc TIMESTAMP, updated_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')
);
CREATE INDEX idx_crm_campaign_scope ON crm_campaigns(organization_id,branch_id,created_at_utc,id);
CREATE TABLE crm_campaign_recipients (
    campaign_id UUID NOT NULL REFERENCES crm_campaigns(id), client_id UUID NOT NULL REFERENCES clients(id), consent_revision INTEGER NOT NULL CHECK(consent_revision>0),
    PRIMARY KEY(campaign_id,client_id)
);
CREATE INDEX idx_crm_campaign_recipient ON crm_campaign_recipients(client_id,campaign_id);
CREATE TABLE crm_campaign_events (
    id UUID PRIMARY KEY, campaign_id UUID NOT NULL REFERENCES crm_campaigns(id), revision INTEGER NOT NULL CHECK(revision>=0),
    action VARCHAR(12) NOT NULL CHECK(action IN ('CREATE','EDIT','PUBLISH','CANCEL')),
    title VARCHAR(100) NOT NULL, message VARCHAR(1000) NOT NULL, segment VARCHAR(12) NOT NULL, expires_on DATE NOT NULL,
    reason VARCHAR(300) NOT NULL, actor_account_id UUID NOT NULL REFERENCES accounts(id),
    recorded_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'), UNIQUE(campaign_id,revision)
);
CREATE TABLE crm_campaign_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id), request_id UUID NOT NULL, payload_hash VARCHAR(64) NOT NULL,
    campaign_id UUID REFERENCES crm_campaigns(id), result_revision INTEGER CHECK(result_revision>=0),
    PRIMARY KEY(actor_account_id,request_id),
    CHECK((campaign_id IS NULL AND result_revision IS NULL) OR (campaign_id IS NOT NULL AND result_revision IS NOT NULL))
);
CREATE FUNCTION preserve_crm_campaign_event() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Campaign history is immutable'; END; $$;
CREATE TRIGGER preserve_crm_campaign_history BEFORE UPDATE OR DELETE ON crm_campaign_events FOR EACH ROW EXECUTE FUNCTION preserve_crm_campaign_event();
CREATE TRIGGER preserve_crm_campaign_consent BEFORE UPDATE OR DELETE ON crm_campaign_consent_events FOR EACH ROW EXECUTE FUNCTION preserve_crm_campaign_event();
