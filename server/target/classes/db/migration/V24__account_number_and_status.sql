ALTER TABLE accounts
    ADD COLUMN account_number VARCHAR(20)
        GENERATED ALWAYS AS ('YS' || lpad(user_id::text, 8, '0')) STORED,
    ADD COLUMN status VARCHAR(10) NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE', 'DISABLED'));

ALTER TABLE accounts ADD CONSTRAINT uq_accounts_account_number UNIQUE (account_number);
