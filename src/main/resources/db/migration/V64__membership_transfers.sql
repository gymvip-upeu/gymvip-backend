-- Traslado moves the existing member venue, never the immutable paid coverage.
-- No legacy text or plan name is interpreted as consent to allow transfers.
ALTER TABLE plans ADD COLUMN transfer_allowed BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE plans ADD COLUMN transfer_policy_revision BIGINT NOT NULL DEFAULT 0 CHECK (transfer_policy_revision >= 0);

CREATE TABLE membership_transfers (
    id UUID PRIMARY KEY,
    request_id UUID NOT NULL,
    requester_account_id UUID NOT NULL REFERENCES accounts(id),
    client_id UUID NOT NULL REFERENCES clients(id),
    membership_id UUID NOT NULL REFERENCES memberships(id),
    organization_id UUID NOT NULL REFERENCES organizations(id),
    origin_branch_id UUID NOT NULL REFERENCES branches(id),
    destination_branch_id UUID NOT NULL REFERENCES branches(id),
    plan_id UUID NOT NULL REFERENCES plans(id),
    status VARCHAR(20) NOT NULL DEFAULT 'PENDIENTE' CHECK (status IN ('PENDIENTE','APROBADA','RECHAZADA','CANCELADA')),
    reason VARCHAR(500) NOT NULL CHECK (length(btrim(reason)) > 0),
    decision_reason VARCHAR(500),
    decided_by UUID REFERENCES accounts(id),
    requested_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_at TIMESTAMPTZ,
    UNIQUE(requester_account_id,request_id),
    CHECK (origin_branch_id <> destination_branch_id),
    CHECK ((status='PENDIENTE' AND decided_at IS NULL AND decided_by IS NULL AND decision_reason IS NULL)
        OR (status<>'PENDIENTE' AND decided_at IS NOT NULL AND decided_by IS NOT NULL AND decision_reason IS NOT NULL AND length(btrim(decision_reason)) > 0))
);
CREATE UNIQUE INDEX uq_membership_transfer_pending ON membership_transfers(client_id) WHERE status='PENDIENTE';
CREATE INDEX idx_membership_transfers_scope ON membership_transfers(organization_id,origin_branch_id,requested_at DESC);

-- Recheck recipients when reading, counting, marking or archiving an operational notice.
CREATE VIEW membership_transfer_notices AS
SELECT n.id,a.id AS account_id,n.title,n.payload AS message,n.created_at_utc AS created_at
FROM notification_outbox n JOIN accounts a ON n.recipient=a.id::text
JOIN membership_transfers t ON n.inbox_item_id=t.id::text
WHERE n.channel='APP' AND n.status='AVAILABLE' AND n.idempotency_key LIKE 'transfer:%'
  AND a.status='ACTIVO' AND NOT a.must_change_password
  AND NOT EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=a.id AND roles.role_id IN ('SUPER_ADMIN','SOPORTE_PLATAFORMA'))
  AND (a.id=t.requester_account_id OR (
    COALESCE(a.organization_id,(SELECT organization_id FROM branches WHERE id=a.primary_branch_id))=t.organization_id
    AND (a.primary_branch_id IS NULL OR EXISTS(SELECT 1 FROM branches b WHERE b.id=a.primary_branch_id AND b.organization_id=t.organization_id AND b.status='ACTIVO'))
    AND EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=a.id
      AND (roles.role_id IN ('ADMIN_EMPRESA','ADMIN','GERENTE_GENERAL','GERENTE')
        OR roles.role_id='GERENTE_SEDE' AND a.primary_branch_id IN (t.origin_branch_id,t.destination_branch_id)))
    AND (NOT EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=a.id AND roles.role_id='GERENTE_SEDE')
      OR a.primary_branch_id IN (t.origin_branch_id,t.destination_branch_id))));
