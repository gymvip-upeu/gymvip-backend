-- Synthetic counter orders have an independent command identity, never the member's cart.
CREATE TABLE supplement_pos_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    order_id UUID UNIQUE REFERENCES supplement_orders(id) ON DELETE CASCADE,
    created_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (actor_account_id, request_id)
);
