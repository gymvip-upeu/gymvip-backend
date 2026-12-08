-- Additive guards: historical shifts are neither rewritten nor certified valid.
ALTER TABLE staff_shifts ADD CONSTRAINT ck_new_staff_shift_window CHECK (
    start_time<>end_time AND EXTRACT(SECOND FROM start_time)=0 AND EXTRACT(SECOND FROM end_time)=0
    AND EXTRACT(EPOCH FROM (end_time-start_time+CASE WHEN end_time<start_time THEN INTERVAL '1 day' ELSE INTERVAL '0 days' END)) BETWEEN 900 AND 57600
) NOT VALID;
CREATE INDEX idx_schedule_staff_shifts ON staff_shifts(account_id,shift_date,branch_id) WHERE status='PROGRAMADO';
CREATE INDEX idx_schedule_trainer_classes ON gym_classes(trainer_account_id,starts_at) WHERE status='PROGRAMADA';
