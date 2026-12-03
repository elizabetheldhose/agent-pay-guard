-- Demo users (the hosted demo profile). A demo user is created by "Try the demo" and has no phone number,
-- so the phone becomes optional, but only for a demo user: every other user still needs a valid number.
-- A NULL phone passes the existing format CHECK and the UNIQUE constraint (many NULLs are allowed).
ALTER TABLE app_user ALTER COLUMN phone_e164 DROP NOT NULL;
ALTER TABLE app_user ADD COLUMN is_demo BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE app_user ADD CONSTRAINT ck_app_user_phone_unless_demo CHECK (is_demo OR phone_e164 IS NOT NULL);

-- The cleanup job and the daily account cap look demo users up by age.
CREATE INDEX idx_app_user_demo_created ON app_user (created_at) WHERE is_demo;
