CREATE TABLE managed_images (
 id UUID PRIMARY KEY,
 purpose VARCHAR(20) NOT NULL CHECK (purpose IN ('AVATAR','COMMERCIAL','SUPPORT')),
 account_id UUID NOT NULL REFERENCES accounts(id),
 organization_id UUID REFERENCES organizations(id),
 ticket_id UUID REFERENCES platform_support_tickets(id) ON DELETE CASCADE,
 request_id UUID,
 file_name VARCHAR(160) NOT NULL,
 content_type VARCHAR(20) NOT NULL CHECK (content_type IN ('image/png','image/jpeg')),
 size_bytes INTEGER NOT NULL CHECK (size_bytes BETWEEN 1 AND 5242880),
 content_hash CHAR(64) NOT NULL,
 image_bytes BYTEA NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
 CHECK (octet_length(image_bytes)=size_bytes),
 CHECK ((purpose='AVATAR' AND organization_id IS NULL AND ticket_id IS NULL)
     OR (purpose='COMMERCIAL' AND organization_id IS NOT NULL AND ticket_id IS NULL)
     OR (purpose='SUPPORT' AND organization_id IS NOT NULL AND ticket_id IS NOT NULL))
);
CREATE UNIQUE INDEX managed_avatar_owner ON managed_images(account_id) WHERE purpose='AVATAR';
CREATE UNIQUE INDEX managed_support_request ON managed_images(ticket_id,request_id) WHERE purpose='SUPPORT';
CREATE INDEX managed_commercial_owner ON managed_images(organization_id) WHERE purpose='COMMERCIAL';
ALTER TABLE accounts ADD COLUMN avatar_url VARCHAR(100);
ALTER TABLE organization_commercial_profiles ADD COLUMN services_json TEXT NOT NULL DEFAULT '[]';
ALTER TABLE organization_commercial_profiles ADD COLUMN location_reference VARCHAR(600);

CREATE TABLE account_email_changes (
 id UUID PRIMARY KEY,
 account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
 old_email VARCHAR(150) NOT NULL,
 new_email VARCHAR(150) NOT NULL,
 code_hash VARCHAR(100),
 attempts INTEGER NOT NULL DEFAULT 0,
 dispatched BOOLEAN NOT NULL DEFAULT FALSE,
 created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
 expires_at TIMESTAMPTZ NOT NULL,
 consumed_at TIMESTAMPTZ
);
CREATE INDEX account_email_changes_owner ON account_email_changes(account_id,created_at);
