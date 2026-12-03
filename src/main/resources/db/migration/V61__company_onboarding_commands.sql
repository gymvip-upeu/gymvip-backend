ALTER TABLE organizations ADD COLUMN legal_name VARCHAR(200);
ALTER TABLE organization_requests
    DROP CONSTRAINT organization_requests_estimated_members_check,
    ADD CONSTRAINT organization_requests_estimated_members_nonnegative CHECK (estimated_members >= 0),
    ALTER COLUMN business_name TYPE VARCHAR(200),
    ALTER COLUMN address TYPE TEXT,
    ALTER COLUMN legal_version DROP NOT NULL,
    ADD COLUMN origin VARCHAR(20) NOT NULL DEFAULT 'PUBLIC' CHECK (origin IN ('PUBLIC','ADMIN_DIRECT')),
    ADD COLUMN created_by UUID REFERENCES accounts(id),
    ADD COLUMN contact_authorized_by UUID REFERENCES accounts(id),
    ADD COLUMN contact_authorized_at TIMESTAMPTZ,
    ADD COLUMN contact_activated_at TIMESTAMPTZ,
    ADD CONSTRAINT company_direct_creator CHECK (origin <> 'ADMIN_DIRECT' OR created_by IS NOT NULL);

CREATE TABLE company_onboarding_commands (
    actor_id UUID NOT NULL REFERENCES accounts(id),
    command_type VARCHAR(20) NOT NULL,
    command_id UUID NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    request_id UUID REFERENCES organization_requests(id),
    PRIMARY KEY (actor_id, command_type, command_id)
);
