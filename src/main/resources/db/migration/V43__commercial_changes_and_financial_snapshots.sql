CREATE TABLE commercial_changes (
 id UUID PRIMARY KEY,
 organization_id UUID NOT NULL REFERENCES organizations(id),
 version INTEGER NOT NULL CHECK(version>0),
 status VARCHAR(20) NOT NULL CHECK(status IN ('PROPOSED','QUESTIONED','ACCEPTED','APPLIED','SUPERSEDED')),
 motive VARCHAR(2000) NOT NULL,
 terms_text TEXT NOT NULL,
 percentage_rate NUMERIC(6,4) NOT NULL CHECK(percentage_rate BETWEEN 0 AND 1),
 max_branches INTEGER NOT NULL CHECK(max_branches>0),
 max_users INTEGER NOT NULL CHECK(max_users>0),
 effective_at TIMESTAMPTZ NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 proposed_by UUID NOT NULL REFERENCES accounts(id),
 accepted_at TIMESTAMPTZ,
 accepted_by UUID REFERENCES accounts(id),
 applied_at TIMESTAMPTZ,
 consultation_text VARCHAR(2000),
 UNIQUE(organization_id,version)
);
CREATE UNIQUE INDEX commercial_changes_outstanding ON commercial_changes(organization_id)
 WHERE status IN ('PROPOSED','QUESTIONED','ACCEPTED');
CREATE TABLE commercial_change_notices (
 id UUID PRIMARY KEY,
 change_id UUID NOT NULL REFERENCES commercial_changes(id),
 account_id UUID NOT NULL REFERENCES accounts(id),
 title VARCHAR(160) NOT NULL,
 message VARCHAR(3000) NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX commercial_change_notices_recipient ON commercial_change_notices(account_id,created_at DESC);

CREATE TABLE membership_financials (
 payment_id UUID PRIMARY KEY REFERENCES payment_records(id),
 organization_id UUID NOT NULL REFERENCES organizations(id),
 branch_id UUID REFERENCES branches(id),
 commercial_change_id UUID REFERENCES commercial_changes(id),
 listed_amount_pen NUMERIC(12,2) NOT NULL CHECK(listed_amount_pen>=0),
 paid_amount_pen NUMERIC(12,2) NOT NULL CHECK(paid_amount_pen>0),
 discount_amount_pen NUMERIC(12,2) NOT NULL CHECK(discount_amount_pen>=0),
 refunded_amount_pen NUMERIC(12,2) NOT NULL DEFAULT 0 CHECK(refunded_amount_pen>=0 AND refunded_amount_pen<=paid_amount_pen),
 percentage_rate NUMERIC(6,4),
 platform_commission_pen NUMERIC(12,2),
 gateway_fee_pen NUMERIC(12,2),
 gym_net_amount_pen NUMERIC(12,2),
 status VARCHAR(25) NOT NULL CHECK(status IN ('PENDING_TERMS','PENDING_FEE','READY')),
 payment_method VARCHAR(50) NOT NULL,
 fee_reference VARCHAR(150),
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE membership_financial_refunds (
 id UUID PRIMARY KEY,
 payment_id UUID NOT NULL REFERENCES membership_financials(payment_id),
 request_id UUID NOT NULL UNIQUE,
 amount_pen NUMERIC(12,2) NOT NULL CHECK(amount_pen>0),
 commission_reversal_pen NUMERIC(12,2) NOT NULL CHECK(commission_reversal_pen>=0),
 reason VARCHAR(500) NOT NULL,
 refund_reference VARCHAR(150) NOT NULL,
 recorded_by VARCHAR(150) NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(payment_id,refund_reference)
);
CREATE INDEX membership_financials_org_created ON membership_financials(organization_id,created_at DESC);

ALTER TABLE group_promotions ADD COLUMN priority INTEGER NOT NULL DEFAULT 0;
CREATE TABLE group_promotion_redemptions (
 group_enrollment_id UUID NOT NULL REFERENCES group_enrollments(id),
 client_id UUID NOT NULL REFERENCES clients(id),
 payment_id UUID NOT NULL,
 PRIMARY KEY(group_enrollment_id,client_id),
 UNIQUE(payment_id)
);
CREATE FUNCTION enforce_commercial_capacity() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE org UUID; limit_value INTEGER; current_usage INTEGER; contracted commercial_changes%ROWTYPE;
BEGIN
 IF TG_TABLE_NAME='branches' THEN
  IF NEW.status<>'ACTIVO' THEN RETURN NEW; END IF;
  IF TG_OP='UPDATE' AND OLD.status='ACTIVO' AND OLD.organization_id=NEW.organization_id THEN RETURN NEW; END IF;
  org:=NEW.organization_id;
 ELSE
  IF NEW.role_id IN ('CLIENTE','SUPER_ADMIN','SOPORTE_PLATAFORMA') THEN RETURN NEW; END IF;
  SELECT organization_id INTO org FROM accounts WHERE id=NEW.account_id AND status='ACTIVO';
  IF EXISTS(SELECT 1 FROM account_roles WHERE account_id=NEW.account_id AND role_id NOT IN ('CLIENTE','SUPER_ADMIN','SOPORTE_PLATAFORMA')) THEN RETURN NEW; END IF;
 END IF;
 IF org IS NULL THEN RETURN NEW; END IF;
 PERFORM id FROM organizations WHERE id=org FOR UPDATE;
 SELECT * INTO contracted FROM commercial_changes WHERE organization_id=org AND status IN ('ACCEPTED','APPLIED') AND effective_at<=CURRENT_TIMESTAMP ORDER BY version DESC LIMIT 1;
 IF NOT FOUND THEN RETURN NEW; END IF;
 IF TG_TABLE_NAME='branches' THEN
  limit_value:=contracted.max_branches;
  SELECT COUNT(*) INTO current_usage FROM branches WHERE organization_id=org AND status='ACTIVO';
 ELSE
  limit_value:=contracted.max_users;
  SELECT COUNT(*) INTO current_usage FROM accounts a WHERE a.organization_id=org AND a.status='ACTIVO'
   AND EXISTS(SELECT 1 FROM account_roles ar WHERE ar.account_id=a.id AND ar.role_id NOT IN ('CLIENTE','SUPER_ADMIN','SOPORTE_PLATAFORMA'));
 END IF;
 IF current_usage>=limit_value THEN RAISE EXCEPTION 'Se alcanzó el límite de capacidad contratado. Solicita un reajuste.' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER commercial_branch_capacity BEFORE INSERT OR UPDATE OF status,organization_id ON branches
 FOR EACH ROW EXECUTE FUNCTION enforce_commercial_capacity();
CREATE TRIGGER commercial_staff_capacity BEFORE INSERT ON account_roles
 FOR EACH ROW EXECUTE FUNCTION enforce_commercial_capacity();

ALTER TABLE member_signup_challenges ADD COLUMN terms_version VARCHAR(30) NOT NULL DEFAULT 'v1.0';
INSERT INTO legal_document_versions(id,document_code,version,title,summary,content_markdown,effective_date,is_active)
SELECT '43333333-3333-4333-8333-333333333331','TERMS_OF_SERVICE','v2.1-2026-11-29',title,
 'Condiciones del servicio y reajustes comerciales con aceptación expresa',
 content_markdown || E'\n\n## Reajustes del servicio empresarial\nLos cambios de capacidad o comisión se notifican indicando versión, motivo, condiciones y fecha futura de vigencia. El administrador de la empresa puede aceptarlos expresamente o enviar una consulta. La consulta no equivale a aceptación y los cobros anteriores conservan sus condiciones.\n\n## Preferencias digitales\nEl almacenamiento necesario mantiene la sesión y las preferencias. La medición y telemetría opcionales requieren la elección del usuario y pueden desactivarse. Las notificaciones del navegador y del dispositivo se solicitan mediante sus permisos propios.',
 DATE '2026-11-29',TRUE
FROM legal_document_versions WHERE document_code='TERMS_OF_SERVICE'
ORDER BY effective_date DESC,created_at_utc DESC LIMIT 1
ON CONFLICT(document_code,version) DO NOTHING;
UPDATE legal_document_versions SET is_active=FALSE
 WHERE document_code='TERMS_OF_SERVICE' AND version<>'v2.1-2026-11-29';
CREATE FUNCTION enforce_commercial_account_reactivation() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE contracted commercial_changes%ROWTYPE; used INTEGER;
BEGIN
 IF NEW.status<>'ACTIVO' OR (OLD.status='ACTIVO' AND OLD.organization_id IS NOT DISTINCT FROM NEW.organization_id) THEN RETURN NEW; END IF;
 IF NOT EXISTS(SELECT 1 FROM account_roles WHERE account_id=NEW.id AND role_id NOT IN ('CLIENTE','SUPER_ADMIN','SOPORTE_PLATAFORMA')) THEN RETURN NEW; END IF;
 PERFORM id FROM organizations WHERE id=NEW.organization_id FOR UPDATE;
 SELECT * INTO contracted FROM commercial_changes WHERE organization_id=NEW.organization_id AND status IN ('ACCEPTED','APPLIED') AND effective_at<=CURRENT_TIMESTAMP ORDER BY version DESC LIMIT 1;
 IF NOT FOUND THEN RETURN NEW; END IF;
 SELECT COUNT(*) INTO used FROM accounts a WHERE a.organization_id=NEW.organization_id AND a.status='ACTIVO'
  AND a.id<>NEW.id AND EXISTS(SELECT 1 FROM account_roles ar WHERE ar.account_id=a.id AND ar.role_id NOT IN ('CLIENTE','SUPER_ADMIN','SOPORTE_PLATAFORMA'));
 IF used>=contracted.max_users THEN RAISE EXCEPTION 'Se alcanzó el límite de personal contratado.' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER commercial_staff_reactivation BEFORE UPDATE OF status,organization_id ON accounts
 FOR EACH ROW EXECUTE FUNCTION enforce_commercial_account_reactivation();
