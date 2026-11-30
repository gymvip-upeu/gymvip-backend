CREATE TABLE data_import_batches (
    id UUID PRIMARY KEY,
    actor_id UUID NOT NULL REFERENCES accounts(id),
    actor_email VARCHAR(150) NOT NULL,
    organization_id UUID REFERENCES organizations(id),
    branch_id UUID REFERENCES branches(id),
    filename VARCHAR(180) NOT NULL,
    file_hash VARCHAR(64) NOT NULL,
    status VARCHAR(40) NOT NULL,
    inserted_count INTEGER NOT NULL DEFAULT 0,
    skipped_count INTEGER NOT NULL DEFAULT 0,
    staged_count INTEGER NOT NULL DEFAULT 0,
    error_count INTEGER NOT NULL DEFAULT 0,
    summary VARCHAR(1000) NOT NULL,
    created_at TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX data_import_batch_once ON data_import_batches(actor_id,file_hash)
    WHERE status IN ('SUCCESS','SUCCESS_WITH_PENDING','PENDING_APPROVAL');
CREATE INDEX data_import_batch_scope ON data_import_batches(organization_id,branch_id,created_at DESC);
CREATE TABLE data_import_company_staging (
    id UUID PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES data_import_batches(id),
    company_code VARCHAR(60) NOT NULL,
    business_name VARCHAR(150) NOT NULL,
    tax_id VARCHAR(30) NOT NULL,
    contact_email VARCHAR(150) NOT NULL,
    status VARCHAR(40) NOT NULL DEFAULT 'PENDIENTE_APROBACION',
    created_at TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT NOW()
);
