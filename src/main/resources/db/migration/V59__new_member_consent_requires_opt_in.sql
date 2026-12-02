-- Future registrations/imports cannot invent consent from a database default.
-- Existing recorded choices remain intact; no bulk opt-in or opt-out is inferred.
ALTER TABLE clients ALTER COLUMN consent_app SET DEFAULT false;
ALTER TABLE clients ALTER COLUMN consent_whatsapp SET DEFAULT false;
