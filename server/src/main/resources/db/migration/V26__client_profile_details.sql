ALTER TABLE users
    ADD COLUMN date_of_birth DATE,
    ADD COLUMN citizenship_status VARCHAR(30),
    ADD COLUMN street_address VARCHAR(120),
    ADD COLUMN city VARCHAR(80),
    ADD COLUMN state VARCHAR(50),
    ADD COLUMN zip_code VARCHAR(10);
