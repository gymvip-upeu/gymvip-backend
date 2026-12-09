-- New conditions never rewrite acquired plan versions or family relationships.
ALTER TABLE plans DROP CONSTRAINT ck_plan_access_terms;
ALTER TABLE plan_versions DROP CONSTRAINT ck_plan_version_access_terms;
ALTER TABLE plans ADD CONSTRAINT ck_plan_access_terms CHECK (
 (access_mode='FAMILY' AND max_members BETWEEN 2 AND 20 AND included_sessions IS NULL)
 OR (access_mode='CORPORATE' AND max_members BETWEEN 1 AND 200 AND included_sessions IS NULL)
 OR (access_mode IN ('INDIVIDUAL','STUDENT') AND max_members=1 AND included_sessions IS NULL)
 OR (access_mode='SESSIONS' AND max_members=1 AND included_sessions BETWEEN 1 AND 10000 AND included_sessions IS NOT NULL));
ALTER TABLE plan_versions ADD CONSTRAINT ck_plan_version_access_terms CHECK (
 (access_mode='FAMILY' AND max_members BETWEEN 2 AND 20 AND included_sessions IS NULL)
 OR (access_mode='CORPORATE' AND max_members BETWEEN 1 AND 200 AND included_sessions IS NULL)
 OR (access_mode IN ('INDIVIDUAL','STUDENT') AND max_members=1 AND included_sessions IS NULL)
 OR (access_mode='SESSIONS' AND max_members=1 AND included_sessions BETWEEN 1 AND 10000 AND included_sessions IS NOT NULL));

CREATE TABLE membership_corporate_contracts (
 membership_id UUID PRIMARY KEY REFERENCES memberships(id),
 request_id UUID NOT NULL UNIQUE,
 code VARCHAR(14) NOT NULL UNIQUE CHECK(code ~ '^COR-[A-F0-9]{10}$'),
 organization_id UUID NOT NULL REFERENCES organizations(id),
 branch_id UUID NOT NULL REFERENCES branches(id),
 sponsor_ruc VARCHAR(11) NOT NULL CHECK(sponsor_ruc ~ '^[0-9]{11}$'),
 sponsor_name VARCHAR(160) NOT NULL CHECK(LENGTH(BTRIM(sponsor_name))>0),
 revision BIGINT NOT NULL DEFAULT 1 CHECK(revision>0),
 created_by UUID NOT NULL REFERENCES accounts(id),
 created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE TABLE membership_corporate_beneficiaries (
 period_id UUID NOT NULL REFERENCES membership_periods(id),
 client_id UUID NOT NULL REFERENCES clients(id),
 consent_confirmed BOOLEAN NOT NULL CHECK(consent_confirmed),
 assigned_by UUID NOT NULL REFERENCES accounts(id),
 assigned_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
 revoked_at TIMESTAMPTZ,
 revoked_by UUID REFERENCES accounts(id),
 PRIMARY KEY(period_id,client_id)
);
CREATE INDEX idx_corporate_beneficiary_active ON membership_corporate_beneficiaries(client_id,period_id) WHERE revoked_at IS NULL;

CREATE FUNCTION guard_corporate_nomination() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE site UUID; company UUID; holder_site UUID; quota INTEGER; mode_value VARCHAR(20);
BEGIN
 IF TG_OP='UPDATE' THEN
   IF NEW.period_id IS DISTINCT FROM OLD.period_id OR NEW.client_id IS DISTINCT FROM OLD.client_id THEN
     RAISE EXCEPTION 'No se puede cambiar la identidad de una nominacion.' USING ERRCODE='23514';
   END IF;
   IF NEW.revoked_at IS NOT NULL THEN RETURN NEW; END IF;
 END IF;
 SELECT cc.branch_id,cc.organization_id,h.branch_id,v.max_members,v.access_mode INTO site,company,holder_site,quota,mode_value
 FROM membership_periods p JOIN memberships m ON m.id=p.membership_id
 JOIN clients h ON h.id=m.client_id JOIN plan_versions v ON v.id=p.plan_version_id
 JOIN membership_corporate_contracts cc ON cc.membership_id=m.id
 WHERE p.id=NEW.period_id FOR UPDATE OF p;
 IF mode_value IS DISTINCT FROM 'CORPORATE' OR site IS DISTINCT FROM holder_site
   OR NOT EXISTS(SELECT 1 FROM clients c JOIN branches b ON b.id=c.branch_id
      WHERE c.id=NEW.client_id AND c.branch_id=site AND c.status='ACTIVO' AND b.organization_id=company AND b.status='ACTIVO') THEN
   RAISE EXCEPTION 'Beneficiario incompatible con el contrato corporativo o su sede.' USING ERRCODE='23514';
 END IF;
 IF NOT EXISTS(SELECT 1 FROM membership_corporate_beneficiaries WHERE period_id=NEW.period_id AND client_id=NEW.client_id)
   AND (SELECT COUNT(*) FROM membership_corporate_beneficiaries WHERE period_id=NEW.period_id)>=quota THEN
   RAISE EXCEPTION 'El periodo alcanzo su limite de personas nominadas.' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER guard_corporate_nominee BEFORE INSERT OR UPDATE ON membership_corporate_beneficiaries
 FOR EACH ROW EXECUTE FUNCTION guard_corporate_nomination();

-- Same eighteen columns consumed by coverage, reservations, attendance and own-account projections.
CREATE OR REPLACE VIEW membership_access_periods AS
WITH paid AS (
 SELECT p.id AS period_id,m.id AS membership_id,m.client_id AS holder_client_id,h.branch_id,
  v.id AS plan_version_id,v.plan_id,v.name AS plan_name,v.access_mode,v.max_members,v.included_sessions,
  p.start_date,p.end_date,p.family_revision,COALESCE(sb.used_sessions,0) AS used_sessions,
  CASE WHEN v.access_mode='STUDENT' THEN EXISTS(SELECT 1 FROM student_verifications sv WHERE sv.client_id=m.client_id
   AND sv.revoked_at IS NULL AND sv.valid_from<=p.start_date AND sv.valid_until>=p.end_date-1) ELSE TRUE END AS eligible
 FROM membership_periods p JOIN memberships m ON m.id=p.membership_id JOIN clients h ON h.id=m.client_id
 JOIN plan_versions v ON v.id=p.plan_version_id LEFT JOIN membership_session_balances sb ON sb.period_id=p.id
 WHERE (h.status='ACTIVO' OR v.access_mode='CORPORATE') AND p.cancelled_at_utc IS NULL
  AND m.service_code='GYM' AND m.status IN ('VIGENTE','POR_VENCER','VENCIDO')
  AND EXISTS(SELECT 1 FROM payment_records r WHERE r.period_id=p.id AND r.membership_id=m.id
   AND r.currency='PEN' AND r.amount_pen=v.price_pen
   AND COALESCE((SELECT SUM(fr.amount_pen) FROM membership_financial_refunds fr WHERE fr.payment_id=r.id),0)<r.amount_pen)
)
SELECT q.period_id,q.membership_id,q.holder_client_id,q.branch_id,q.plan_version_id,q.plan_id,q.plan_name,
 q.access_mode,q.max_members,q.included_sessions,q.start_date,q.end_date,q.family_revision,q.used_sessions,
 (q.eligible AND q.access_mode<>'CORPORATE') AS eligible,q.holder_client_id AS client_id,FALSE AS beneficiary,
 CASE WHEN q.access_mode='SESSIONS' THEN GREATEST(q.included_sessions-q.used_sessions,0) ELSE NULL END AS remaining_sessions
FROM paid q
UNION ALL
SELECT q.*,f.client_id,TRUE AS beneficiary,NULL::INTEGER AS remaining_sessions
FROM paid q JOIN membership_family_members f ON f.period_id=q.period_id AND f.revoked_at IS NULL
JOIN clients c ON c.id=f.client_id AND c.status='ACTIVO' AND c.branch_id=q.branch_id WHERE q.access_mode='FAMILY'
UNION ALL
SELECT q.*,n.client_id,TRUE AS beneficiary,NULL::INTEGER AS remaining_sessions
FROM paid q JOIN membership_corporate_contracts cc ON cc.membership_id=q.membership_id AND cc.branch_id=q.branch_id
JOIN branches b ON b.id=cc.branch_id AND b.organization_id=cc.organization_id AND b.status='ACTIVO'
JOIN membership_corporate_beneficiaries n ON n.period_id=q.period_id AND n.revoked_at IS NULL
JOIN clients c ON c.id=n.client_id AND c.status='ACTIVO' AND c.branch_id=cc.branch_id
WHERE q.access_mode='CORPORATE';
