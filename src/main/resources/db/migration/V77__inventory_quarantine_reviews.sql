CREATE TABLE inventory_quarantine_state (
    source_line_id UUID PRIMARY KEY REFERENCES order_return_lines(id),
    revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0)
);
CREATE TABLE inventory_quarantine_reviews (
    id UUID PRIMARY KEY,
    source_line_id UUID NOT NULL REFERENCES order_return_lines(id),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    branch_id UUID NOT NULL REFERENCES branches(id),
    action VARCHAR(12) NOT NULL CHECK(action IN ('RELEASE','DISCARD','RETAIN')),
    quantity INTEGER NOT NULL CHECK(quantity>0),
    revision_before INTEGER NOT NULL CHECK(revision_before>=0),
    revision_after INTEGER NOT NULL CHECK(revision_after=revision_before+1),
    reference_hash VARCHAR(64) NOT NULL,
    reference_masked VARCHAR(12) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    inspected BOOLEAN NOT NULL CHECK(inspected),
    eligible_for_sale BOOLEAN NOT NULL CHECK(eligible_for_sale=(action='RELEASE')),
    stock_movement_id UUID UNIQUE REFERENCES supplement_stock_movements(id),
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    recorded_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    UNIQUE(source_line_id,revision_before),
    UNIQUE(source_line_id,reference_hash,action),
    CHECK((action='RELEASE' AND stock_movement_id IS NOT NULL) OR (action<>'RELEASE' AND stock_movement_id IS NULL))
);
CREATE INDEX idx_quarantine_review_source ON inventory_quarantine_reviews(source_line_id,revision_after);
CREATE INDEX idx_quarantine_review_scope ON inventory_quarantine_reviews(organization_id,branch_id,recorded_at_utc,id);
CREATE TABLE inventory_quarantine_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL,
    source_line_id UUID NOT NULL REFERENCES order_return_lines(id),
    payload_hash VARCHAR(64) NOT NULL,
    review_id UUID REFERENCES inventory_quarantine_reviews(id),
    result_revision INTEGER,
    PRIMARY KEY(actor_account_id,request_id),
    CHECK((review_id IS NULL AND result_revision IS NULL) OR (review_id IS NOT NULL AND result_revision IS NOT NULL))
);

CREATE FUNCTION guard_inventory_quarantine_review() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE source order_return_lines%ROWTYPE; current_revision INTEGER; consumed BIGINT; product_id UUID;
BEGIN
    IF TG_OP<>'INSERT' THEN RAISE EXCEPTION 'Quarantine reviews preserve inspection history'; END IF;
    SELECT * INTO source FROM order_return_lines WHERE id=NEW.source_line_id FOR UPDATE;
    IF NOT FOUND OR source.disposition<>'QUARANTINE' OR NOT EXISTS(
        SELECT 1 FROM order_return_settlements s JOIN order_payment_receipts r ON r.id=s.receipt_id
        WHERE s.id=source.settlement_id AND s.organization_id=NEW.organization_id AND s.branch_id=NEW.branch_id
            AND r.environment='SANDBOX') THEN RAISE EXCEPTION 'Quarantine review does not match the original lot scope'; END IF;
    SELECT revision INTO current_revision FROM inventory_quarantine_state WHERE source_line_id=source.id FOR UPDATE;
    IF NOT FOUND OR current_revision<>NEW.revision_before THEN RAISE EXCEPTION 'Quarantine revision changed'; END IF;
    SELECT COALESCE(SUM(quantity) FILTER(WHERE action IN ('RELEASE','DISCARD')),0) INTO consumed
        FROM inventory_quarantine_reviews WHERE source_line_id=source.id;
    IF consumed+NEW.quantity>source.quantity THEN RAISE EXCEPTION 'Quarantine decision exceeds remaining units'; END IF;
    IF NEW.action='RELEASE' THEN
        SELECT supplement_id INTO product_id FROM supplement_order_items WHERE id=source.order_item_id;
        IF NOT EXISTS(SELECT 1 FROM supplement_stock_movements m WHERE m.id=NEW.stock_movement_id AND m.supplement_id=product_id
            AND m.movement_type='ENTRADA' AND m.quantity=NEW.quantity AND m.new_stock-m.previous_stock=NEW.quantity)
            OR EXISTS(SELECT 1 FROM order_return_lines l WHERE l.stock_movement_id=NEW.stock_movement_id) THEN
            RAISE EXCEPTION 'Quarantine release does not match its own Kardex entry';
        END IF;
    END IF;
    UPDATE inventory_quarantine_state SET revision=revision+1 WHERE source_line_id=source.id;
    RETURN NEW;
END $$;
CREATE TRIGGER guard_inventory_quarantine_review BEFORE INSERT OR UPDATE OR DELETE ON inventory_quarantine_reviews
    FOR EACH ROW EXECUTE FUNCTION guard_inventory_quarantine_review();
