ALTER TABLE gym_classes ADD COLUMN revision INTEGER NOT NULL DEFAULT 0 CHECK (revision >= 0);
CREATE TABLE class_reservation_requests (
    client_id UUID NOT NULL REFERENCES clients(id),
    request_id UUID NOT NULL,
    class_id UUID NOT NULL REFERENCES gym_classes(id),
    reservation_id UUID NOT NULL REFERENCES class_reservations(id),
    PRIMARY KEY (client_id, request_id)
);
CREATE INDEX idx_class_reservations_member_open ON class_reservations(client_id, class_id)
    WHERE status IN ('RESERVADA', 'LISTA_ESPERA');

CREATE TABLE training_class_cancellations (
    class_id UUID PRIMARY KEY REFERENCES gym_classes(id),
    cancelled_by UUID NOT NULL REFERENCES accounts(id),
    reason VARCHAR(300) NOT NULL CHECK (length(trim(reason)) BETWEEN 5 AND 300),
    previous_revision INTEGER NOT NULL,
    cancelled_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
