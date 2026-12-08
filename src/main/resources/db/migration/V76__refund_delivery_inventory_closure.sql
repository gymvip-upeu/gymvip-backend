CREATE TABLE order_return_settlements (
    id UUID PRIMARY KEY,
    receipt_id UUID NOT NULL REFERENCES order_payment_receipts(id),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    branch_id UUID NOT NULL REFERENCES branches(id),
    mode VARCHAR(30) NOT NULL CHECK(mode IN ('CANCEL_UNDELIVERED','CONTINUE_ADJUSTMENT','RECEIVE_RETURN','NO_PHYSICAL_RETURN')),
    receipt_revision_before INTEGER NOT NULL CHECK(receipt_revision_before>=0),
    receipt_revision_after INTEGER NOT NULL CHECK(receipt_revision_after=receipt_revision_before+1),
    refunded_snapshot_pen NUMERIC(12,2) NOT NULL CHECK(refunded_snapshot_pen>0),
    physical_value_pen NUMERIC(12,2) NOT NULL CHECK(physical_value_pen>=0),
    receiving_reference_hash VARCHAR(64),
    reference_masked VARCHAR(20) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    hold_released BOOLEAN NOT NULL,
    order_status VARCHAR(40) NOT NULL,
    fulfillment_status VARCHAR(40) NOT NULL,
    recorded_by VARCHAR(150) NOT NULL,
    recorded_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    UNIQUE(receipt_id,receipt_revision_before),
    CHECK(mode<>'RECEIVE_RETURN' OR receiving_reference_hash IS NOT NULL)
);
CREATE UNIQUE INDEX ux_return_receiving_reference ON order_return_settlements(organization_id,receiving_reference_hash)
    WHERE receiving_reference_hash IS NOT NULL;
CREATE INDEX idx_return_settlement_receipt ON order_return_settlements(receipt_id,recorded_at_utc,id);

CREATE TABLE order_return_lines (
    id UUID PRIMARY KEY,
    settlement_id UUID NOT NULL REFERENCES order_return_settlements(id),
    order_item_id UUID NOT NULL REFERENCES supplement_order_items(id),
    disposition VARCHAR(20) NOT NULL CHECK(disposition IN ('RESTOCK','QUARANTINE','DISCARD')),
    quantity INTEGER NOT NULL CHECK(quantity>0),
    stock_movement_id UUID UNIQUE REFERENCES supplement_stock_movements(id),
    UNIQUE(settlement_id,order_item_id,disposition),
    CHECK((disposition='RESTOCK' AND stock_movement_id IS NOT NULL) OR (disposition<>'RESTOCK' AND stock_movement_id IS NULL))
);
CREATE INDEX idx_return_lines_order_item ON order_return_lines(order_item_id);
CREATE TABLE order_return_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL,
    order_id UUID NOT NULL REFERENCES supplement_orders(id),
    payload_hash VARCHAR(64) NOT NULL,
    settlement_id UUID REFERENCES order_return_settlements(id),
    result_revision INTEGER,
    PRIMARY KEY(actor_account_id,request_id),
    CHECK((settlement_id IS NULL AND result_revision IS NULL) OR (settlement_id IS NOT NULL AND result_revision IS NOT NULL))
);

CREATE FUNCTION guard_return_settlement() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP<>'INSERT' THEN RAISE EXCEPTION 'Return decisions preserve history'; END IF;
    IF NOT EXISTS(SELECT 1 FROM order_payment_receipts r WHERE r.id=NEW.receipt_id AND r.organization_id=NEW.organization_id
        AND r.branch_id=NEW.branch_id AND r.environment='SANDBOX' AND r.refunded_pen=NEW.refunded_snapshot_pen
        AND r.revision=NEW.receipt_revision_before) THEN RAISE EXCEPTION 'Return decision does not match the payment snapshot'; END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guard_return_settlement BEFORE INSERT OR UPDATE OR DELETE ON order_return_settlements
    FOR EACH ROW EXECUTE FUNCTION guard_return_settlement();

CREATE FUNCTION guard_return_line() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE sold supplement_order_items%ROWTYPE; decision order_return_settlements%ROWTYPE; handled BIGINT;
BEGIN
    IF TG_OP<>'INSERT' THEN RAISE EXCEPTION 'Return lines preserve physical history'; END IF;
    SELECT * INTO sold FROM supplement_order_items WHERE id=NEW.order_item_id FOR UPDATE;
    SELECT * INTO decision FROM order_return_settlements WHERE id=NEW.settlement_id;
    IF sold.id IS NULL OR decision.id IS NULL OR decision.mode NOT IN ('CANCEL_UNDELIVERED','RECEIVE_RETURN')
        OR NOT EXISTS(SELECT 1 FROM order_payment_receipts r WHERE r.id=decision.receipt_id AND r.order_id=sold.order_id) THEN
        RAISE EXCEPTION 'Return line does not belong to this decision';
    END IF;
    SELECT COALESCE(SUM(quantity),0) INTO handled FROM order_return_lines WHERE order_item_id=sold.id;
    IF handled+NEW.quantity>sold.quantity THEN RAISE EXCEPTION 'Returned units exceed ordered units'; END IF;
    IF NEW.disposition='RESTOCK' AND NOT EXISTS(SELECT 1 FROM supplement_stock_movements m
        WHERE m.id=NEW.stock_movement_id AND m.supplement_id=sold.supplement_id AND m.movement_type='ENTRADA'
            AND m.quantity=NEW.quantity AND m.new_stock-m.previous_stock=NEW.quantity) THEN
        RAISE EXCEPTION 'Restocked units do not match Kardex';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guard_return_line BEFORE INSERT OR UPDATE OR DELETE ON order_return_lines
    FOR EACH ROW EXECUTE FUNCTION guard_return_line();
