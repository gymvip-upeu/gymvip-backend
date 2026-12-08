-- No historical order, payment or cash balance is reconstructed by this migration.
CREATE TABLE order_payment_receipts (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE REFERENCES supplement_orders(id),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    branch_id UUID NOT NULL REFERENCES branches(id),
    environment VARCHAR(20) NOT NULL CHECK(environment='SANDBOX'),
    source VARCHAR(8) NOT NULL CHECK(source IN ('APP','POS')),
    method VARCHAR(20) NOT NULL CHECK(method IN ('EFECTIVO','YAPE','PLIN','TRANSFERENCIA','TARJETA')),
    proof VARCHAR(24) NOT NULL CHECK(proof IN ('COUNTER_CONFIRMED','STAFF_REVIEWED','PROVIDER_VERIFIED')),
    provider VARCHAR(32) NOT NULL,
    identity_hash VARCHAR(64) NOT NULL,
    reference_masked VARCHAR(12) NOT NULL,
    amount_pen NUMERIC(12,2) NOT NULL CHECK(amount_pen>0),
    refunded_pen NUMERIC(12,2) NOT NULL DEFAULT 0 CHECK(refunded_pen>=0 AND refunded_pen<=amount_pen),
    status VARCHAR(16) NOT NULL DEFAULT 'RECORDED' CHECK(status IN ('RECORDED','REVIEW')),
    revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0),
    recorded_by VARCHAR(150) NOT NULL,
    recorded_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    UNIQUE(organization_id,environment,provider,identity_hash),
    CHECK((proof='COUNTER_CONFIRMED' AND method='EFECTIVO' AND provider='COUNTER')
        OR (proof='STAFF_REVIEWED' AND method IN ('YAPE','PLIN','TRANSFERENCIA') AND provider='MANUAL_' || method)
        OR (proof='PROVIDER_VERIFIED' AND method='TARJETA' AND provider IN ('MERCADOPAGO_SANDBOX','CULQI')))
);
CREATE INDEX idx_order_payment_receipts_scope ON order_payment_receipts(organization_id,branch_id,recorded_at_utc,id);
ALTER TABLE cash_movements ADD COLUMN payment_receipt_id UUID REFERENCES order_payment_receipts(id);
CREATE UNIQUE INDEX ux_cash_movement_payment_receipt ON cash_movements(payment_receipt_id) WHERE payment_receipt_id IS NOT NULL;
CREATE INDEX idx_cash_movement_unlinked_manual ON cash_movements(cash_register_id,payment_method,amount_pen)
    WHERE payment_receipt_id IS NULL AND source_module='CAJA_MANUAL' AND movement_type='INGRESO';
CREATE UNIQUE INDEX ux_app_order_cash_posting ON cash_movements(source_module,reference_id)
    WHERE source_module='APP_ORDER_SANDBOX' AND reference_id IS NOT NULL;

CREATE TABLE order_payment_receipt_reviews (
    id UUID PRIMARY KEY,
    receipt_id UUID NOT NULL REFERENCES order_payment_receipts(id),
    observation_hash VARCHAR(64) NOT NULL,
    reason VARCHAR(100) NOT NULL,
    refunded_pen NUMERIC(12,2),
    observed_at_utc TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    UNIQUE(receipt_id,observation_hash)
);

CREATE FUNCTION guard_order_payment_receipt() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Payment receipts preserve financial history'; END IF;
    IF TG_OP='UPDATE' AND ROW(NEW.id,NEW.order_id,NEW.organization_id,NEW.branch_id,NEW.environment,NEW.source,NEW.method,
        NEW.proof,NEW.provider,NEW.identity_hash,NEW.reference_masked,NEW.amount_pen,NEW.recorded_by,NEW.recorded_at_utc)
        IS DISTINCT FROM ROW(OLD.id,OLD.order_id,OLD.organization_id,OLD.branch_id,OLD.environment,OLD.source,OLD.method,
        OLD.proof,OLD.provider,OLD.identity_hash,OLD.reference_masked,OLD.amount_pen,OLD.recorded_by,OLD.recorded_at_utc) THEN
        RAISE EXCEPTION 'Payment receipt facts are immutable';
    END IF;
    IF TG_OP='UPDATE' AND (NEW.refunded_pen<OLD.refunded_pen OR (OLD.status='REVIEW' AND NEW.status<>'REVIEW')) THEN
        RAISE EXCEPTION 'Payment observation cannot be silently reverted';
    END IF;
    IF TG_OP='INSERT' AND NOT EXISTS(SELECT 1 FROM supplement_orders o JOIN branches b ON b.id=o.branch_id
        WHERE o.id=NEW.order_id AND o.branch_id=NEW.branch_id AND b.organization_id=NEW.organization_id
        AND o.total_pen=NEW.amount_pen AND o.payment_environment='SANDBOX'
        AND NEW.source=CASE WHEN EXISTS(SELECT 1 FROM supplement_pos_commands p WHERE p.order_id=o.id) THEN 'POS' ELSE 'APP' END
        AND NEW.method=CASE o.payment_method WHEN 'EFECTIVO_MOSTRADOR' THEN 'EFECTIVO'
            WHEN 'TRANSFERENCIA_MANUAL' THEN 'TRANSFERENCIA' WHEN 'TARJETA_PASARELA' THEN 'TARJETA' ELSE o.payment_method END) THEN
        RAISE EXCEPTION 'Payment receipt does not match order scope, environment or amount';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guard_order_payment_receipt BEFORE INSERT OR UPDATE OR DELETE ON order_payment_receipts
    FOR EACH ROW EXECUTE FUNCTION guard_order_payment_receipt();

CREATE FUNCTION guard_cash_payment_link() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='DELETE' THEN
        IF OLD.payment_receipt_id IS NOT NULL THEN RAISE EXCEPTION 'Linked cash movement preserves its financial history'; END IF;
        RETURN OLD;
    END IF;
    IF TG_OP='UPDATE' AND OLD.payment_receipt_id IS NOT NULL AND ROW(NEW.payment_receipt_id,NEW.cash_register_id,NEW.branch_id,
        NEW.movement_type,NEW.source_module,NEW.amount_pen,NEW.payment_method,NEW.concept,NEW.reference_id,NEW.actor_email,NEW.created_at_utc,NEW.reverses_id)
        IS DISTINCT FROM ROW(OLD.payment_receipt_id,OLD.cash_register_id,OLD.branch_id,OLD.movement_type,OLD.source_module,
        OLD.amount_pen,OLD.payment_method,OLD.concept,OLD.reference_id,OLD.actor_email,OLD.created_at_utc,OLD.reverses_id) THEN
        RAISE EXCEPTION 'Linked cash movement preserves its financial facts';
    END IF;
    IF NEW.payment_receipt_id IS NOT NULL AND NOT EXISTS(SELECT 1 FROM order_payment_receipts r JOIN cash_registers c ON c.id=NEW.cash_register_id
        WHERE r.id=NEW.payment_receipt_id AND r.branch_id=NEW.branch_id AND c.branch_id=r.branch_id AND c.organization_id=r.organization_id
        AND c.payment_environment='SANDBOX' AND r.environment='SANDBOX' AND NEW.movement_type='INGRESO'
        AND r.method=NEW.payment_method AND r.amount_pen=NEW.amount_pen) THEN
        RAISE EXCEPTION 'Cash link does not match verified payment facts';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guard_cash_payment_link BEFORE INSERT OR UPDATE OR DELETE ON cash_movements FOR EACH ROW EXECUTE FUNCTION guard_cash_payment_link();
