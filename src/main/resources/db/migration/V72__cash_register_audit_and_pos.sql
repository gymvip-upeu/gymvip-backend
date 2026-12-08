-- Preserve historical balances without claiming how their methods were reconciled.
ALTER TABLE cash_registers ADD COLUMN payment_environment VARCHAR(24) NOT NULL DEFAULT 'LEGACY_UNCLASSIFIED';
ALTER TABLE cash_registers ADD COLUMN revision INTEGER NOT NULL DEFAULT 0 CHECK (revision>=0);
ALTER TABLE cash_registers ADD COLUMN variance_reason VARCHAR(300);
ALTER TABLE cash_registers ALTER COLUMN opened_at_utc SET DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC');
ALTER TABLE cash_movements ALTER COLUMN created_at_utc SET DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC');
CREATE UNIQUE INDEX ux_cash_register_sandbox_open ON cash_registers(branch_id)
    WHERE status='ABIERTA' AND payment_environment='SANDBOX';

ALTER TABLE cash_movements ADD COLUMN reverses_id UUID REFERENCES cash_movements(id);
CREATE UNIQUE INDEX ux_cash_movement_reversal ON cash_movements(reverses_id) WHERE reverses_id IS NOT NULL;
CREATE UNIQUE INDEX ux_cash_movement_pos ON cash_movements(source_module,reference_id)
    WHERE source_module='POS_SANDBOX' AND reference_id IS NOT NULL;
CREATE INDEX idx_cash_movements_register_date ON cash_movements(cash_register_id,created_at_utc,id);
ALTER TABLE supplement_pos_commands ADD COLUMN cash_register_id UUID REFERENCES cash_registers(id);

CREATE TABLE cash_operation_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    cash_register_id UUID REFERENCES cash_registers(id),
    movement_id UUID REFERENCES cash_movements(id),
    result_status VARCHAR(20),
    result_revision INTEGER,
    created_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    PRIMARY KEY(actor_account_id,request_id)
);
