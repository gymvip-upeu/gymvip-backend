ALTER TABLE data_import_batches
    ADD COLUMN import_scope VARCHAR(24) CHECK (import_scope IN ('GLOBAL_MULTIEMPRESA','EMPRESA','SEDE')),
    ADD COLUMN decisions JSONB NOT NULL DEFAULT '[]',
    ADD COLUMN last_preview_hash VARCHAR(64),
    ADD COLUMN active_attempt UUID,
    ADD COLUMN claim_expires_at TIMESTAMP WITH TIME ZONE;

CREATE UNIQUE INDEX data_import_resumable_identity ON data_import_batches(actor_id,file_hash)
    WHERE import_scope IS NOT NULL;

CREATE TABLE data_import_units (
    batch_id UUID NOT NULL REFERENCES data_import_batches(id) ON DELETE CASCADE,
    company_code VARCHAR(60) NOT NULL,
    status VARCHAR(40) NOT NULL,
    total_rows INTEGER NOT NULL CHECK (total_rows >= 0),
    pending_rows INTEGER NOT NULL DEFAULT 0 CHECK (pending_rows >= 0),
    error_rows INTEGER NOT NULL DEFAULT 0 CHECK (error_rows >= 0),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    row_outcomes JSONB NOT NULL DEFAULT '{}',
    PRIMARY KEY (batch_id,company_code)
);

CREATE INDEX data_import_company_staging_lookup ON data_import_company_staging(company_code,tax_id);
