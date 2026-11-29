CREATE TABLE platform_support_tickets (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id),
    branch_id UUID REFERENCES branches(id),
    reporter_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL,
    assigned_to UUID REFERENCES accounts(id),
    subject VARCHAR(140) NOT NULL,
    description VARCHAR(4000) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','IN_PROGRESS','RESOLVED')),
    resolution_reason VARCHAR(2000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(reporter_id, request_id)
);
CREATE INDEX support_ticket_company_idx ON platform_support_tickets(organization_id, branch_id, created_at DESC);
CREATE INDEX support_ticket_assignment_idx ON platform_support_tickets(assigned_to, status);

CREATE TABLE platform_support_messages (
    id UUID PRIMARY KEY,
    ticket_id UUID NOT NULL REFERENCES platform_support_tickets(id),
    author_id UUID NOT NULL REFERENCES accounts(id),
    request_id UUID NOT NULL,
    message VARCHAR(4000) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(ticket_id, request_id)
);
