ALTER TABLE data_import_company_staging
    ADD COLUMN company_request_id UUID REFERENCES organization_requests(id),
    ADD COLUMN linked_by UUID REFERENCES accounts(id),
    ADD COLUMN linked_at TIMESTAMPTZ,
    ADD COLUMN link_required BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT import_company_case_link_complete CHECK (
        (company_request_id IS NULL AND linked_by IS NULL AND linked_at IS NULL) OR
        (company_request_id IS NOT NULL AND linked_by IS NOT NULL AND linked_at IS NOT NULL)
    );
-- Preserve the original RUC-based resume contract for batches staged before V62.
ALTER TABLE data_import_company_staging ALTER COLUMN link_required SET DEFAULT TRUE;
CREATE INDEX import_company_case_unit ON data_import_company_staging(batch_id,company_code);
