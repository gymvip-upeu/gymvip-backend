CREATE TABLE training_spaces (
    id UUID PRIMARY KEY,
    branch_id UUID NOT NULL REFERENCES branches(id),
    code VARCHAR(10) NOT NULL UNIQUE,
    name VARCHAR(100) NOT NULL CHECK (LENGTH(BTRIM(name)) > 0),
    capacity INTEGER NOT NULL CHECK (capacity BETWEEN 1 AND 1000),
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVO' CHECK (status IN ('ACTIVO','INACTIVO')),
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision > 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(id,branch_id)
);
CREATE UNIQUE INDEX uq_training_space_branch_name ON training_spaces(branch_id,LOWER(BTRIM(name)));
ALTER TABLE gym_classes ADD COLUMN space_id UUID;
ALTER TABLE gym_classes ADD CONSTRAINT fk_class_space_branch FOREIGN KEY(space_id,branch_id) REFERENCES training_spaces(id,branch_id);
CREATE INDEX idx_class_space_start ON gym_classes(space_id,starts_at) WHERE status='PROGRAMADA' AND space_id IS NOT NULL;
