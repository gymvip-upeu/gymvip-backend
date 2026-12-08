-- Append-only refund facts. Do not reconstruct earlier refunds or rewrite cash history.
CREATE TABLE order_payment_refunds (
    id UUID PRIMARY KEY,
    receipt_id UUID NOT NULL REFERENCES order_payment_receipts(id),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    branch_id UUID NOT NULL REFERENCES branches(id),
    proof VARCHAR(24) NOT NULL CHECK(proof IN ('MANUAL_CONFIRMED','PROVIDER_OBSERVED')),
    method VARCHAR(20) NOT NULL CHECK(method IN ('EFECTIVO','YAPE','PLIN','TRANSFERENCIA','TARJETA')),
    identity_hash VARCHAR(64) NOT NULL,
    reference_masked VARCHAR(12) NOT NULL,
    amount_pen NUMERIC(12,2) NOT NULL CHECK(amount_pen>0),
    observed_total_pen NUMERIC(12,2),
    reason VARCHAR(500) NOT NULL,
    recorded_by VARCHAR(150) NOT NULL,
    recorded_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    CHECK((proof='MANUAL_CONFIRMED' AND observed_total_pen IS NULL AND method<>'TARJETA')
        OR (proof='PROVIDER_OBSERVED' AND observed_total_pen>=amount_pen AND method='TARJETA')),
    UNIQUE(organization_id,method,identity_hash)
);
CREATE INDEX idx_order_refunds_scope_date ON order_payment_refunds(organization_id,branch_id,recorded_at_utc,id);
CREATE INDEX idx_order_refunds_receipt ON order_payment_refunds(receipt_id,recorded_at_utc,id);
CREATE UNIQUE INDEX ux_order_refund_observed_total ON order_payment_refunds(receipt_id,observed_total_pen)
    WHERE proof='PROVIDER_OBSERVED';
ALTER TABLE cash_movements ADD COLUMN payment_refund_id UUID REFERENCES order_payment_refunds(id);
ALTER TABLE cash_movements ADD CONSTRAINT ck_cash_one_financial_fact CHECK(payment_receipt_id IS NULL OR payment_refund_id IS NULL);
CREATE UNIQUE INDEX ux_cash_movement_refund ON cash_movements(payment_refund_id) WHERE payment_refund_id IS NOT NULL;

CREATE TABLE order_payment_refund_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    receipt_id UUID NOT NULL REFERENCES order_payment_receipts(id),
    refund_id UUID REFERENCES order_payment_refunds(id),
    result_revision INTEGER,
    created_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    PRIMARY KEY(actor_account_id,request_id),
    CHECK((refund_id IS NULL AND result_revision IS NULL) OR (refund_id IS NOT NULL AND result_revision IS NOT NULL))
);

CREATE FUNCTION guard_order_payment_refund() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE receipt order_payment_receipts%ROWTYPE;
BEGIN
    IF TG_OP<>'INSERT' THEN RAISE EXCEPTION 'Refunds preserve original financial facts'; END IF;
    SELECT * INTO receipt FROM order_payment_receipts WHERE id=NEW.receipt_id FOR UPDATE;
    IF NOT FOUND OR receipt.environment<>'SANDBOX' OR receipt.organization_id<>NEW.organization_id
        OR receipt.branch_id<>NEW.branch_id OR receipt.method<>NEW.method
        OR receipt.refunded_pen+NEW.amount_pen>receipt.amount_pen THEN
        RAISE EXCEPTION 'Refund scope, method or available amount does not match receipt';
    END IF;
    IF (NEW.proof='MANUAL_CONFIRMED' AND receipt.proof='PROVIDER_VERIFIED')
        OR (NEW.proof='PROVIDER_OBSERVED' AND (receipt.proof<>'PROVIDER_VERIFIED'
            OR NEW.observed_total_pen<>receipt.refunded_pen+NEW.amount_pen)) THEN
        RAISE EXCEPTION 'Refund proof does not match receipt';
    END IF;
    UPDATE order_payment_receipts SET refunded_pen=refunded_pen+NEW.amount_pen,status='REVIEW',revision=revision+1 WHERE id=receipt.id;
    RETURN NEW;
END $$;
CREATE TRIGGER guard_order_payment_refund BEFORE INSERT OR UPDATE OR DELETE ON order_payment_refunds
    FOR EACH ROW EXECUTE FUNCTION guard_order_payment_refund();

CREATE FUNCTION guard_cash_refund_link() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='DELETE' THEN
        IF OLD.payment_refund_id IS NOT NULL THEN RAISE EXCEPTION 'Linked refund movement preserves history'; END IF;
        RETURN OLD;
    END IF;
    IF TG_OP='UPDATE' AND OLD.payment_refund_id IS NOT NULL AND ROW(NEW.id,NEW.payment_refund_id,NEW.cash_register_id,NEW.branch_id,
        NEW.movement_type,NEW.source_module,NEW.amount_pen,NEW.payment_method,NEW.concept,NEW.reference_id,NEW.actor_email,NEW.created_at_utc,NEW.reverses_id)
        IS DISTINCT FROM ROW(OLD.id,OLD.payment_refund_id,OLD.cash_register_id,OLD.branch_id,OLD.movement_type,OLD.source_module,
        OLD.amount_pen,OLD.payment_method,OLD.concept,OLD.reference_id,OLD.actor_email,OLD.created_at_utc,OLD.reverses_id) THEN
        RAISE EXCEPTION 'Refund movement facts are immutable';
    END IF;
    IF NEW.reverses_id IS NOT NULL AND EXISTS(SELECT 1 FROM cash_movements m WHERE m.id=NEW.reverses_id
        AND (m.payment_receipt_id IS NOT NULL OR m.payment_refund_id IS NOT NULL)) THEN
        RAISE EXCEPTION 'Payment or refund facts cannot be reversed by a manual movement';
    END IF;
    IF NEW.payment_refund_id IS NOT NULL AND NOT EXISTS(
        SELECT 1 FROM order_payment_refunds f JOIN cash_registers c ON c.id=NEW.cash_register_id
        WHERE f.id=NEW.payment_refund_id AND f.proof='MANUAL_CONFIRMED' AND f.branch_id=NEW.branch_id
            AND c.branch_id=f.branch_id AND c.organization_id=f.organization_id AND c.payment_environment='SANDBOX'
            AND NEW.movement_type='EGRESO' AND NEW.payment_method=f.method AND NEW.amount_pen=f.amount_pen AND NEW.reverses_id IS NULL) THEN
        RAISE EXCEPTION 'Cash movement does not match manual refund';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guard_cash_refund_link BEFORE INSERT OR UPDATE OR DELETE ON cash_movements
    FOR EACH ROW EXECUTE FUNCTION guard_cash_refund_link();
