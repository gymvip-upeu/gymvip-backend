-- New audiences opt in independently; existing member tokens are never copied.
CREATE TABLE account_device_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    device_token VARCHAR(500) NOT NULL,
    platform VARCHAR(20) NOT NULL CHECK(platform='ANDROID'),
    session_token VARCHAR(128) REFERENCES sessions(token) ON DELETE SET NULL,
    is_active BOOLEAN NOT NULL DEFAULT true,
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(account_id,device_token)
);
CREATE UNIQUE INDEX uq_account_push_active_token ON account_device_tokens(device_token) WHERE is_active;

CREATE TABLE company_request_device_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    request_id UUID NOT NULL REFERENCES organization_requests(id) ON DELETE CASCADE,
    installation_id UUID NOT NULL,
    device_token VARCHAR(500) NOT NULL,
    platform VARCHAR(20) NOT NULL CHECK(platform='ANDROID'),
    consent BOOLEAN NOT NULL CHECK(consent),
    consented_at_utc TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_active BOOLEAN NOT NULL DEFAULT true,
    updated_at_utc TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX uq_request_push_active_installation ON company_request_device_tokens(request_id,installation_id) WHERE is_active;
CREATE UNIQUE INDEX uq_request_push_active_token ON company_request_device_tokens(device_token) WHERE is_active;
ALTER TABLE notification_outbox ADD COLUMN owner_account_id UUID REFERENCES accounts(id) ON DELETE CASCADE;
ALTER TABLE notification_outbox ADD COLUMN owner_request_subscription_id UUID REFERENCES company_request_device_tokens(id) ON DELETE CASCADE;
ALTER TABLE notification_outbox ADD CONSTRAINT ck_affiliation_push_owner CHECK(channel<>'PUSH_AFFILIATION' OR
    (owner_client_id IS NULL AND ((owner_account_id IS NOT NULL)::int+(owner_request_subscription_id IS NOT NULL)::int)=1));
CREATE INDEX idx_affiliation_push_claims ON notification_outbox(status,push_claimed_at_utc) WHERE channel='PUSH_AFFILIATION';

-- A shared FCM address belongs to exactly one audience. Locks also cover existing
-- member registration so switching between guest, member and platform is safe.
CREATE FUNCTION affiliation_push_exclusive_device() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.is_active THEN
        PERFORM pg_advisory_xact_lock(hashtextextended(NEW.device_token,0));
        IF TG_TABLE_NAME<>'member_device_tokens' THEN
            UPDATE member_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE device_token=NEW.device_token AND is_active;
        END IF;
        IF TG_TABLE_NAME<>'account_device_tokens' THEN
            UPDATE account_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE device_token=NEW.device_token AND is_active;
        END IF;
        IF TG_TABLE_NAME<>'company_request_device_tokens' THEN
            UPDATE company_request_device_tokens SET is_active=false,updated_at_utc=CURRENT_TIMESTAMP WHERE device_token=NEW.device_token AND is_active;
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER trg_member_push_exclusive AFTER INSERT OR UPDATE OF device_token,is_active ON member_device_tokens FOR EACH ROW EXECUTE FUNCTION affiliation_push_exclusive_device();
CREATE TRIGGER trg_account_push_exclusive AFTER INSERT OR UPDATE OF device_token,is_active ON account_device_tokens FOR EACH ROW EXECUTE FUNCTION affiliation_push_exclusive_device();
CREATE TRIGGER trg_request_push_exclusive AFTER INSERT OR UPDATE OF device_token,is_active ON company_request_device_tokens FOR EACH ROW EXECUTE FUNCTION affiliation_push_exclusive_device();

CREATE FUNCTION affiliation_push_activity_time() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status IS DISTINCT FROM OLD.status OR NEW.review_notes IS DISTINCT FROM OLD.review_notes THEN
        NEW.updated_at_utc=GREATEST(COALESCE(NEW.updated_at_utc,clock_timestamp() AT TIME ZONE 'UTC'),OLD.updated_at_utc+INTERVAL '1 microsecond');
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER trg_affiliation_activity BEFORE UPDATE ON organization_requests FOR EACH ROW EXECUTE FUNCTION affiliation_push_activity_time();

-- Outbox and business mutation commit or roll back together. Only generic text is
-- persisted for push, and each per-device/event idempotency key is deterministic.
CREATE FUNCTION enqueue_affiliation_push() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE item TEXT;
BEGIN
    IF TG_OP='UPDATE' AND NEW.status IS NOT DISTINCT FROM OLD.status AND NEW.review_notes IS NOT DISTINCT FROM OLD.review_notes THEN RETURN NEW; END IF;
    item=CONCAT('affiliation:',NEW.id,':',(EXTRACT(EPOCH FROM COALESCE(NEW.updated_at_utc,NEW.created_at_utc))*1000000)::bigint);
    INSERT INTO notification_outbox(idempotency_key,channel,recipient,title,payload,status,inbox_item_id,owner_account_id,binding_session_token)
    SELECT 'affiliation_'||md5(item||':'||d.id||':'||d.session_token),'PUSH_AFFILIATION',d.device_token,'GYM VIP','Hay una actualización de afiliación.','PENDING',item,d.account_id,d.session_token
    FROM account_device_tokens d JOIN accounts a ON a.id=d.account_id JOIN sessions s ON s.token=d.session_token AND s.account_id=a.id
    WHERE d.is_active AND a.status='ACTIVO' AND NOT a.must_change_password AND s.expires_at>CURRENT_TIMESTAMP
      AND EXISTS(SELECT 1 FROM account_roles ar WHERE ar.account_id=a.id AND ar.role_id='SUPER_ADMIN')
    ON CONFLICT(idempotency_key) DO NOTHING;
    IF TG_OP='UPDATE' THEN
        INSERT INTO notification_outbox(idempotency_key,channel,recipient,title,payload,status,inbox_item_id,owner_request_subscription_id)
        SELECT 'affiliation_'||md5(item||':'||d.id),'PUSH_AFFILIATION',d.device_token,'GYM VIP','Hay una actualización de tu solicitud.','PENDING',item,d.id
        FROM company_request_device_tokens d WHERE d.request_id=NEW.id AND d.is_active AND d.consent
        ON CONFLICT(idempotency_key) DO NOTHING;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER trg_affiliation_push AFTER INSERT OR UPDATE ON organization_requests FOR EACH ROW EXECUTE FUNCTION enqueue_affiliation_push();
