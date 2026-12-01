ALTER TABLE account_email_changes
    ADD COLUMN dispatch_outcome_unknown BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT account_email_changes_dispatch_outcome
        CHECK (NOT (dispatched AND dispatch_outcome_unknown));
