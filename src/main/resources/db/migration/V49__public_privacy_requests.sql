-- Public intake is distinct from authenticated account deletion and never acts on an account.
CREATE TABLE privacy_requests (
 id UUID PRIMARY KEY,
 request_id UUID NOT NULL UNIQUE,
 tracking_code UUID NOT NULL UNIQUE,
 full_name VARCHAR(160) NOT NULL,
 email VARCHAR(254) NOT NULL,
 reason VARCHAR(2000) NOT NULL DEFAULT '',
 status VARCHAR(24) NOT NULL DEFAULT 'RECEIVED'
   CHECK (status IN ('RECEIVED','IDENTITY_PENDING','UNDER_REVIEW','ANSWERED','REJECTED')),
 verification_reference VARCHAR(200) NOT NULL DEFAULT '',
 response_reference VARCHAR(200) NOT NULL DEFAULT '',
 version INTEGER NOT NULL DEFAULT 0,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX privacy_requests_queue ON privacy_requests(status,created_at,id);
CREATE TABLE privacy_request_events (
 id UUID PRIMARY KEY,
 request_id UUID NOT NULL REFERENCES privacy_requests(id),
 actor_email VARCHAR(254) NOT NULL,
 previous_status VARCHAR(24) NOT NULL,
 next_status VARCHAR(24) NOT NULL,
 verification_reference VARCHAR(200) NOT NULL,
 response_reference VARCHAR(200) NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
