-- No default classification, permissions or entitlements are assigned to historical organizations.
CREATE TABLE organization_business_profiles (
    organization_id UUID PRIMARY KEY REFERENCES organizations(id) ON DELETE CASCADE,
    primary_business_type VARCHAR(32) NOT NULL CHECK (primary_business_type IN ('GYM','CROSSFIT','PILATES','YOGA','DANCE','MARTIAL_ARTS')),
    enabled_disciplines_json JSONB NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision > 0),
    updated_by UUID REFERENCES accounts(id) ON DELETE SET NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_business_disciplines_array CHECK (jsonb_typeof(enabled_disciplines_json) = 'array'),
    CONSTRAINT ck_business_disciplines_count CHECK (jsonb_array_length(enabled_disciplines_json) BETWEEN 1 AND 6),
    CONSTRAINT ck_business_disciplines_supported CHECK (enabled_disciplines_json <@ '["GYM","CROSSFIT","PILATES","YOGA","DANCE","MARTIAL_ARTS"]'::jsonb),
    CONSTRAINT ck_primary_business_selected CHECK (enabled_disciplines_json ? primary_business_type)
);
