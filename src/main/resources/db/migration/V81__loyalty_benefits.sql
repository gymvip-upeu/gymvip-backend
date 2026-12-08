CREATE TABLE loyalty_benefits (
    id UUID PRIMARY KEY, organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    title VARCHAR(100) NOT NULL CHECK(length(trim(title))>=8), terms VARCHAR(1000) NOT NULL CHECK(length(trim(terms))>=10),
    category VARCHAR(20) NOT NULL CHECK(category IN ('TRAINING','WELLBEING','EXPERIENCE')),
    points_cost INTEGER NOT NULL CHECK(points_cost BETWEEN 1 AND 10000), capacity INTEGER NOT NULL CHECK(capacity BETWEEN 1 AND 10000),
    minimum_tier VARCHAR(15) NOT NULL CHECK(minimum_tier IN ('BRONCE','ORO','BLACK_VIP')), expires_on DATE NOT NULL,
    status VARCHAR(10) NOT NULL CHECK(status IN ('DRAFT','ACTIVE','INACTIVE')), revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0),
    created_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'), updated_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')
);
CREATE INDEX idx_loyalty_benefit_scope ON loyalty_benefits(organization_id,branch_id,status,created_at_utc,id);
CREATE TABLE loyalty_benefit_preferences (
    client_id UUID NOT NULL REFERENCES clients(id), organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    categories VARCHAR(60) NOT NULL DEFAULT 'EXPERIENCE,TRAINING,WELLBEING', sort_order VARCHAR(10) NOT NULL DEFAULT 'NEWEST' CHECK(sort_order IN ('NEWEST','COST_ASC')),
    only_affordable BOOLEAN NOT NULL DEFAULT false, revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0),
    PRIMARY KEY(client_id,organization_id,branch_id)
);
CREATE TABLE loyalty_benefit_requests (
    id UUID PRIMARY KEY, benefit_id UUID NOT NULL REFERENCES loyalty_benefits(id), client_id UUID NOT NULL REFERENCES clients(id),
    organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    points_cost INTEGER NOT NULL CHECK(points_cost BETWEEN 1 AND 10000), status VARCHAR(12) NOT NULL CHECK(status IN ('REQUESTED','FULFILLED','CANCELLED')),
    revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0), points_transaction_id UUID NOT NULL UNIQUE REFERENCES loyalty_transactions(id),
    refund_transaction_id UUID UNIQUE REFERENCES loyalty_transactions(id),
    created_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'), updated_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    CHECK((status='CANCELLED')=(refund_transaction_id IS NOT NULL))
);
CREATE UNIQUE INDEX ux_loyalty_benefit_member ON loyalty_benefit_requests(benefit_id,client_id) WHERE status<>'CANCELLED';
CREATE INDEX idx_loyalty_benefit_queue ON loyalty_benefit_requests(organization_id,branch_id,status,created_at_utc,id);
CREATE INDEX idx_loyalty_benefit_history ON loyalty_benefit_requests(client_id,organization_id,created_at_utc,id);
CREATE TABLE loyalty_benefit_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id), request_id UUID NOT NULL, payload_hash VARCHAR(64) NOT NULL,
    organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id), client_id UUID REFERENCES clients(id),
    result_id UUID, result_revision INTEGER CHECK(result_revision>=0), balance_revision INTEGER CHECK(balance_revision>0),
    PRIMARY KEY(actor_account_id,request_id), CHECK((result_id IS NULL)=(result_revision IS NULL))
);
CREATE TABLE loyalty_benefit_events (
    id UUID PRIMARY KEY, entity_id UUID NOT NULL, entity_type VARCHAR(15) NOT NULL CHECK(entity_type IN ('BENEFIT','REQUEST','PREFERENCES')),
    organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    revision INTEGER NOT NULL CHECK(revision>=0), action VARCHAR(15) NOT NULL, reason VARCHAR(300) NOT NULL, snapshot JSONB NOT NULL,
    actor_account_id UUID NOT NULL REFERENCES accounts(id), recorded_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    UNIQUE(entity_type,entity_id,organization_id,branch_id,revision)
);
CREATE FUNCTION preserve_loyalty_benefit_event() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Benefit history is immutable'; END; $$;
CREATE TRIGGER preserve_loyalty_benefit_history BEFORE UPDATE OR DELETE ON loyalty_benefit_events FOR EACH ROW EXECUTE FUNCTION preserve_loyalty_benefit_event();
