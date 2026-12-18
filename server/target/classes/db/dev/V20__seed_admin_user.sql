INSERT INTO users (username, email, password_hash, role)
VALUES (
    'admin',
    'admin@example.com',
    '$2b$10$yb22AnT/f89iNMJYOspQI.Zozylb1IPOklHoUk8FqAgMRiUCUF7Wy',
    'ADMIN'
)
ON CONFLICT (username) DO UPDATE
SET email = EXCLUDED.email,
    password_hash = EXCLUDED.password_hash,
    role = EXCLUDED.role;
