-- Record the operating scope at dispatch time. Existing rows have no
-- verified origin and must not be attributed from the client's current branch.
ALTER TABLE sent_reminder_dispatches
    ADD COLUMN dispatch_organization_id UUID,
    ADD COLUMN dispatch_branch_id UUID,
    ADD COLUMN recipient_masked VARCHAR(6),
    ADD CONSTRAINT ck_reminder_dispatch_scope_pair
        CHECK ((dispatch_organization_id IS NULL) = (dispatch_branch_id IS NULL));

CREATE INDEX idx_reminder_dispatch_scoped_history
    ON sent_reminder_dispatches (dispatch_organization_id, dispatch_branch_id, created_at DESC, id)
    WHERE dispatch_organization_id IS NOT NULL;
