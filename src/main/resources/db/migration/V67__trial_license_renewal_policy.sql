-- Trial licenses never opt into renewal. Preserve historical dates, fees and entitlements.
UPDATE saas_licenses SET auto_renew = FALSE WHERE status = 'TRIAL' AND auto_renew;

ALTER TABLE saas_licenses ALTER COLUMN auto_renew SET DEFAULT FALSE;
ALTER TABLE saas_licenses ADD CONSTRAINT ck_trial_license_no_auto_renew
    CHECK (status <> 'TRIAL' OR auto_renew = FALSE);
