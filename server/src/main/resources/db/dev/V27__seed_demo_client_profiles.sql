UPDATE users SET
    date_of_birth = DATE '1990-04-12',
    citizenship_status = 'US_CITIZEN',
    street_address = '123 Main Street',
    city = 'Austin',
    state = 'TX',
    zip_code = '78701'
WHERE username = 'alice';

UPDATE users SET
    date_of_birth = DATE '1985-09-30',
    citizenship_status = 'PERMANENT_RESIDENT',
    street_address = '456 Oak Avenue',
    city = 'Denver',
    state = 'CO',
    zip_code = '80202'
WHERE username = 'bob';
