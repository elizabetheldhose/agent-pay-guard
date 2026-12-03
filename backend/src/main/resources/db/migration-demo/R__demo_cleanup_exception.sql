-- DEMO PROFILE ONLY. This location is added to spring.flyway.locations by application-demo.properties and by
-- nothing else, so no other deployment has this exception.
--
-- The shared migrations make ledger_entry, cart_snapshot and cart_snapshot_line append-only through
-- trust_reject_change(), which always raises. The hosted demo has to delete a demo user's data 24 hours after it
-- was created, so here (and only here) the function is replaced by one that lets exactly one thing through:
--
--   a DELETE, inside a transaction that has set limely.demo_cleanup = 'on' (SET LOCAL, so it ends with the
--   transaction), of a row whose owner is a demo user (app_user.is_demo).
--
-- UPDATE and TRUNCATE are still refused for everyone, and so is a DELETE of any non-demo user's row, whatever the
-- setting says. A repeatable migration, so it always runs after every versioned one and never collides with a
-- version number added later.
CREATE OR REPLACE FUNCTION trust_reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    owner_is_demo BOOLEAN;
BEGIN
    IF TG_OP = 'DELETE' AND coalesce(current_setting('limely.demo_cleanup', true), '') = 'on' THEN
        IF TG_TABLE_NAME = 'cart_snapshot_line' THEN
            SELECT u.is_demo INTO owner_is_demo
            FROM cart_snapshot s JOIN app_user u ON u.id = s.user_id
            WHERE s.id = OLD.snapshot_id;
        ELSE
            SELECT u.is_demo INTO owner_is_demo FROM app_user u WHERE u.id = OLD.user_id;
        END IF;
        IF owner_is_demo IS TRUE THEN
            RETURN OLD;
        END IF;
    END IF;
    RAISE EXCEPTION '% is append-only: % is not allowed', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;
