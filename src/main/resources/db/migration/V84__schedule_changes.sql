ALTER TABLE staff_shifts ADD COLUMN revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0);
-- A malformed historical window may be cancelled without inventing replacement hours.
ALTER TABLE staff_shifts DROP CONSTRAINT ck_new_staff_shift_window;
ALTER TABLE staff_shifts ADD CONSTRAINT ck_new_staff_shift_window CHECK (status<>'PROGRAMADO' OR (
    start_time<>end_time AND EXTRACT(SECOND FROM start_time)=0 AND EXTRACT(SECOND FROM end_time)=0
    AND EXTRACT(EPOCH FROM (end_time-start_time+CASE WHEN end_time<start_time THEN INTERVAL '1 day' ELSE INTERVAL '0 days' END)) BETWEEN 900 AND 57600
)) NOT VALID;

CREATE TABLE schedule_change_commands (
    actor_account_id UUID NOT NULL REFERENCES accounts(id), request_id UUID NOT NULL, payload_hash VARCHAR(64) NOT NULL,
    organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    resource_kind VARCHAR(5) NOT NULL CHECK(resource_kind IN ('CLASS','SHIFT')), resource_id UUID NOT NULL,
    result_revision INTEGER CHECK(result_revision>0), result_status VARCHAR(12),
    PRIMARY KEY(actor_account_id,request_id), CHECK((result_revision IS NULL)=(result_status IS NULL))
);
CREATE TABLE schedule_change_events (
    id UUID PRIMARY KEY, organization_id UUID NOT NULL REFERENCES organizations(id), branch_id UUID NOT NULL REFERENCES branches(id),
    resource_kind VARCHAR(5) NOT NULL CHECK(resource_kind IN ('CLASS','SHIFT')), resource_id UUID NOT NULL,
    revision INTEGER NOT NULL CHECK(revision>0), action VARCHAR(12) NOT NULL CHECK(action IN ('RESCHEDULE','EDIT','CANCEL')),
    reason VARCHAR(300) NOT NULL, before_snapshot JSONB NOT NULL, after_snapshot JSONB NOT NULL,
    actor_account_id UUID NOT NULL REFERENCES accounts(id), target_account_id UUID REFERENCES accounts(id),
    notice_title VARCHAR(100) NOT NULL, notice_message VARCHAR(500) NOT NULL, recorded_at_utc TIMESTAMP NOT NULL,
    UNIQUE(resource_kind,resource_id,revision)
);
CREATE TRIGGER preserve_schedule_changes BEFORE UPDATE OR DELETE ON schedule_change_events
    FOR EACH ROW EXECUTE FUNCTION preserve_loyalty_benefit_event();
CREATE INDEX idx_schedule_change_target ON schedule_change_events(target_account_id,organization_id,branch_id,recorded_at_utc,id);
CREATE TABLE schedule_change_notice_reads (
    event_id UUID NOT NULL REFERENCES schedule_change_events(id), account_id UUID NOT NULL REFERENCES accounts(id),
    read_at_utc TIMESTAMP NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'), archived_at_utc TIMESTAMP,
    PRIMARY KEY(event_id,account_id)
);

ALTER TABLE class_reservation_events ADD COLUMN class_revision INTEGER NOT NULL DEFAULT 0 CHECK(class_revision>=0);
ALTER TABLE class_reservation_events DROP CONSTRAINT class_reservation_events_event_type_check;
ALTER TABLE class_reservation_events ADD CONSTRAINT class_reservation_events_event_type_check
    CHECK(event_type IN ('RESERVADA','LISTA_ESPERA','PROMOVIDA','CANCELADA','REPROGRAMADA'));
ALTER TABLE class_reservation_events DROP CONSTRAINT class_reservation_events_reservation_id_event_type_key;
ALTER TABLE class_reservation_events ADD CONSTRAINT ux_class_reservation_event_revision UNIQUE(reservation_id,event_type,class_revision);
