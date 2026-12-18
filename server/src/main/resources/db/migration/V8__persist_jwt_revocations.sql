CREATE TABLE jwt_revocations (
    token_id VARCHAR(36) PRIMARY KEY,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_jwt_revocations_expires_at ON jwt_revocations(expires_at);
