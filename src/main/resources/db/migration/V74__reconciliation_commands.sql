CREATE TABLE order_reconciliation_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    order_id UUID NOT NULL REFERENCES supplement_orders(id),
    receipt_id UUID REFERENCES order_payment_receipts(id),
    movement_id UUID REFERENCES cash_movements(id),
    result_revision INTEGER,
    created_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    PRIMARY KEY(actor_account_id,request_id)
);
CREATE INDEX idx_orders_reconciliation_branch_date ON supplement_orders(branch_id,created_at_utc,id);
