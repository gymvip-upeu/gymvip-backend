-- Existing Culqi links keep their provider. No token/credential or order is copied.
ALTER TABLE supplement_payment_links ADD COLUMN provider VARCHAR(32) NOT NULL DEFAULT 'CULQI'
    CHECK(provider IN ('CULQI','MERCADOPAGO_SANDBOX'));
ALTER TABLE supplement_payment_links ADD COLUMN organization_id UUID REFERENCES organizations(id);
ALTER TABLE supplement_payment_links ADD COLUMN gateway_fee_pen NUMERIC(12,2) CHECK(gateway_fee_pen>=0);
ALTER TABLE supplement_payment_links ADD COLUMN merchant_net_pen NUMERIC(12,2) CHECK(merchant_net_pen>=0);
ALTER TABLE supplement_payment_links ADD COLUMN financial_snapshot_status VARCHAR(32) NOT NULL DEFAULT 'PENDING_RECONCILIATION'
    CHECK(financial_snapshot_status IN ('PENDING_RECONCILIATION','PROVIDER_REPORTED'));
ALTER TABLE supplement_payment_links ADD CONSTRAINT ck_mp_checkout_organization
    CHECK(provider<>'MERCADOPAGO_SANDBOX' OR organization_id IS NOT NULL);
ALTER TABLE supplement_payment_links DROP CONSTRAINT supplement_payment_links_status_check;
ALTER TABLE supplement_payment_links ADD CONSTRAINT ck_supplement_link_status
    CHECK(status IN ('CREATING','UNKNOWN','PENDING','EXPIRED','REVIEW','PAID'));
ALTER TABLE supplement_orders ADD COLUMN financial_review_required BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE supplement_orders ADD COLUMN payment_environment VARCHAR(20) NOT NULL DEFAULT 'NOT_CLASSIFIED'
    CHECK(payment_environment IN ('NOT_CLASSIFIED','SANDBOX'));

-- Minimal, immutable observation: never persist a payer, token, raw body or card.
CREATE TABLE supplement_gateway_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    order_id UUID NOT NULL REFERENCES supplement_orders(id),
    provider VARCHAR(32) NOT NULL CHECK(provider='MERCADOPAGO_SANDBOX'),
    provider_payment_id VARCHAR(80) NOT NULL,
    payment_status VARCHAR(40) NOT NULL,
    amount_pen NUMERIC(12,2) NOT NULL CHECK(amount_pen>0),
    refunded_amount_pen NUMERIC(12,2) NOT NULL CHECK(refunded_amount_pen>=0 AND refunded_amount_pen<=amount_pen),
    result VARCHAR(32) NOT NULL CHECK(result IN ('PROCESSING','APPLIED','IGNORED','REVIEW')),
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(organization_id,provider,provider_payment_id,payment_status,refunded_amount_pen)
);
CREATE INDEX idx_supplement_gateway_order ON supplement_gateway_events(order_id,created_at_utc);

-- Durable sandbox commands prevent duplicate or cross-context retries after an uncertain HTTP result.
CREATE TABLE supplement_gateway_commands (
 id UUID PRIMARY KEY,
 organization_id UUID NOT NULL REFERENCES organizations(id),
 order_id UUID NOT NULL REFERENCES supplement_orders(id),
 kind VARCHAR(10) NOT NULL CHECK(kind IN ('CANCEL','REFUND')),
 status VARCHAR(16) NOT NULL CHECK(status IN ('REQUESTED','UNKNOWN','CONFIRMED','REVIEW')),
 actor VARCHAR(150) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 created_at_utc TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(order_id,kind)
);
