ALTER TABLE platform_support_tickets ADD COLUMN deleted_at TIMESTAMPTZ;
ALTER TABLE platform_support_tickets ADD COLUMN deleted_by UUID REFERENCES accounts(id);
CREATE INDEX support_ticket_visible_activity_idx ON platform_support_tickets(updated_at DESC) WHERE deleted_at IS NULL;
