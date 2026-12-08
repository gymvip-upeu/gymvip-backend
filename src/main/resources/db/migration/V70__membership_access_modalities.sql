-- Historical contracts retain individual access. New conditions are copied into immutable plan versions.
ALTER TABLE plans ADD COLUMN access_mode VARCHAR(20) NOT NULL DEFAULT 'INDIVIDUAL';
ALTER TABLE plans ADD COLUMN max_members INTEGER NOT NULL DEFAULT 1;
ALTER TABLE plans ADD COLUMN included_sessions INTEGER;
ALTER TABLE plan_versions ADD COLUMN access_mode VARCHAR(20) NOT NULL DEFAULT 'INDIVIDUAL';
ALTER TABLE plan_versions ADD COLUMN max_members INTEGER NOT NULL DEFAULT 1;
ALTER TABLE plan_versions ADD COLUMN included_sessions INTEGER;

ALTER TABLE plans ADD CONSTRAINT ck_plan_access_terms CHECK (
    (access_mode='FAMILY' AND max_members BETWEEN 2 AND 20 AND included_sessions IS NULL)
    OR (access_mode IN ('INDIVIDUAL','STUDENT') AND max_members=1 AND included_sessions IS NULL)
    OR (access_mode='SESSIONS' AND max_members=1 AND included_sessions IS NOT NULL AND included_sessions BETWEEN 1 AND 10000));
ALTER TABLE plan_versions ADD CONSTRAINT ck_plan_version_access_terms CHECK (
    (access_mode='FAMILY' AND max_members BETWEEN 2 AND 20 AND included_sessions IS NULL)
    OR (access_mode IN ('INDIVIDUAL','STUDENT') AND max_members=1 AND included_sessions IS NULL)
    OR (access_mode='SESSIONS' AND max_members=1 AND included_sessions IS NOT NULL AND included_sessions BETWEEN 1 AND 10000));

ALTER TABLE membership_periods ADD COLUMN family_revision BIGINT NOT NULL DEFAULT 0 CHECK(family_revision>=0);

CREATE TABLE student_verifications (
    id UUID PRIMARY KEY,
    request_id UUID NOT NULL UNIQUE,
    client_id UUID NOT NULL REFERENCES clients(id),
    institution VARCHAR(160) NOT NULL CHECK(LENGTH(BTRIM(institution))>0),
    evidence_reference VARCHAR(200) NOT NULL CHECK(LENGTH(BTRIM(evidence_reference))>0),
    valid_from DATE NOT NULL,
    valid_until DATE NOT NULL CHECK(valid_until>=valid_from),
    verified_by UUID NOT NULL REFERENCES accounts(id),
    verified_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    revoked_at TIMESTAMPTZ,
    revoked_by UUID REFERENCES accounts(id),
    revocation_reason VARCHAR(300)
);
CREATE UNIQUE INDEX uq_student_verification_active ON student_verifications(client_id) WHERE revoked_at IS NULL;

CREATE TABLE membership_family_members (
    period_id UUID NOT NULL REFERENCES membership_periods(id),
    client_id UUID NOT NULL REFERENCES clients(id),
    relationship VARCHAR(24) NOT NULL CHECK(relationship IN ('PAREJA','HIJO_A','PADRE_MADRE','OTRO')),
    consent_confirmed BOOLEAN NOT NULL CHECK(consent_confirmed),
    assigned_by UUID NOT NULL REFERENCES accounts(id),
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    revoked_at TIMESTAMPTZ,
    revoked_by UUID REFERENCES accounts(id),
    PRIMARY KEY(period_id,client_id)
);
CREATE INDEX idx_family_client_active ON membership_family_members(client_id,period_id) WHERE revoked_at IS NULL;

CREATE TABLE membership_session_balances (
    period_id UUID PRIMARY KEY REFERENCES membership_periods(id),
    total_sessions INTEGER NOT NULL CHECK(total_sessions BETWEEN 1 AND 10000),
    used_sessions INTEGER NOT NULL DEFAULT 0 CHECK(used_sessions>=0 AND used_sessions<=total_sessions)
);
CREATE TABLE membership_session_usage (
    attendance_id UUID PRIMARY KEY REFERENCES member_attendance(id),
    period_id UUID NOT NULL REFERENCES membership_session_balances(period_id),
    client_id UUID NOT NULL REFERENCES clients(id),
    attendance_date DATE NOT NULL,
    consumed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(client_id,attendance_date)
);

CREATE FUNCTION protect_plan_access_snapshot() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.access_mode,NEW.max_members,NEW.included_sessions) IS DISTINCT FROM (OLD.access_mode,OLD.max_members,OLD.included_sessions)
       AND (EXISTS(SELECT 1 FROM membership_periods WHERE plan_version_id=OLD.id)
            OR EXISTS(SELECT 1 FROM memberships WHERE plan_version_id=OLD.id)) THEN
        RAISE EXCEPTION 'Las condiciones contratadas requieren una nueva version del plan.' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guard_plan_access_snapshot BEFORE UPDATE ON plan_versions FOR EACH ROW EXECUTE FUNCTION protect_plan_access_snapshot();

CREATE FUNCTION initialize_membership_access_period() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE mode_value VARCHAR(20); sessions_value INTEGER; client_value UUID;
BEGIN
    SELECT v.access_mode,v.included_sessions,m.client_id INTO mode_value,sessions_value,client_value
      FROM plan_versions v JOIN memberships m ON m.id=NEW.membership_id WHERE v.id=NEW.plan_version_id;
    IF mode_value='STUDENT' AND NOT EXISTS(SELECT 1 FROM student_verifications s
        WHERE s.client_id=client_value AND s.revoked_at IS NULL AND s.valid_from<=NEW.start_date
          AND s.valid_until>=NEW.end_date-1) THEN
        RAISE EXCEPTION 'La acreditacion estudiantil debe cubrir todo el periodo.' USING ERRCODE='23514';
    END IF;
    IF mode_value='SESSIONS' THEN
        INSERT INTO membership_session_balances(period_id,total_sessions) VALUES(NEW.id,sessions_value);
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER initialize_membership_access AFTER INSERT ON membership_periods FOR EACH ROW EXECUTE FUNCTION initialize_membership_access_period();

-- Paid evidence and historical versions are shared by coverage, attendance, classes and the management view.
CREATE VIEW membership_access_periods AS
WITH paid AS (
    SELECT p.id AS period_id,m.id AS membership_id,m.client_id AS holder_client_id,h.branch_id,
        v.id AS plan_version_id,v.plan_id,v.name AS plan_name,v.access_mode,v.max_members,v.included_sessions,
        p.start_date,p.end_date,p.family_revision,
        COALESCE(sb.used_sessions,0) AS used_sessions,
        CASE WHEN v.access_mode='STUDENT' THEN EXISTS(SELECT 1 FROM student_verifications sv WHERE sv.client_id=m.client_id
            AND sv.revoked_at IS NULL AND sv.valid_from<=p.start_date AND sv.valid_until>=p.end_date-1) ELSE TRUE END AS eligible
    FROM membership_periods p JOIN memberships m ON m.id=p.membership_id
    JOIN clients h ON h.id=m.client_id AND h.status='ACTIVO'
    JOIN plan_versions v ON v.id=p.plan_version_id
    LEFT JOIN membership_session_balances sb ON sb.period_id=p.id
    WHERE p.cancelled_at_utc IS NULL AND m.service_code='GYM' AND m.status IN ('VIGENTE','POR_VENCER','VENCIDO')
      AND EXISTS(SELECT 1 FROM payment_records r WHERE r.period_id=p.id AND r.membership_id=m.id
        AND r.currency='PEN' AND r.amount_pen=v.price_pen
        AND COALESCE((SELECT SUM(fr.amount_pen) FROM membership_financial_refunds fr WHERE fr.payment_id=r.id),0)<r.amount_pen)
)
SELECT q.*,q.holder_client_id AS client_id,FALSE AS beneficiary,
    CASE WHEN q.access_mode='SESSIONS' THEN GREATEST(q.included_sessions-q.used_sessions,0) ELSE NULL END AS remaining_sessions
FROM paid q
UNION ALL
SELECT q.*,f.client_id,TRUE AS beneficiary,NULL::INTEGER AS remaining_sessions
FROM paid q JOIN membership_family_members f ON f.period_id=q.period_id AND f.revoked_at IS NULL
JOIN clients c ON c.id=f.client_id AND c.status='ACTIVO' AND c.branch_id=q.branch_id
WHERE q.access_mode='FAMILY';

CREATE FUNCTION guard_family_member_period() RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE holder UUID; branch_value UUID; family_limit INTEGER; mode_value VARCHAR(20);
BEGIN
    SELECT m.client_id,c.branch_id,v.max_members,v.access_mode INTO holder,branch_value,family_limit,mode_value
      FROM membership_periods p JOIN memberships m ON m.id=p.membership_id JOIN clients c ON c.id=m.client_id
      JOIN plan_versions v ON v.id=p.plan_version_id WHERE p.id=NEW.period_id FOR UPDATE OF p;
    IF mode_value IS DISTINCT FROM 'FAMILY' OR NEW.client_id=holder
        OR NOT EXISTS(SELECT 1 FROM clients c WHERE c.id=NEW.client_id AND c.branch_id=branch_value AND c.status='ACTIVO') THEN
        RAISE EXCEPTION 'Beneficiario incompatible con el periodo familiar o su sede.' USING ERRCODE='23514';
    END IF;
    IF NOT EXISTS(SELECT 1 FROM membership_family_members WHERE period_id=NEW.period_id AND client_id=NEW.client_id)
        AND 1+(SELECT COUNT(*) FROM membership_family_members WHERE period_id=NEW.period_id)>=family_limit THEN
        RAISE EXCEPTION 'Se alcanzo el limite de personas distintas del periodo familiar.' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guard_family_member BEFORE INSERT ON membership_family_members FOR EACH ROW EXECUTE FUNCTION guard_family_member_period();
