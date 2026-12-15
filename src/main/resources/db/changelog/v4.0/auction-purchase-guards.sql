ALTER TABLE ticket ADD CONSTRAINT ck_ticket_purchase_finite
 CHECK (purchase_price IS NULL OR purchase_price < 'Infinity'::numeric);

CREATE FUNCTION preserve_ticket_purchase_price() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.purchase_price IS DISTINCT FROM OLD.purchase_price THEN
        RAISE EXCEPTION 'Ticket purchase price is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER preserve_ticket_purchase_price BEFORE UPDATE OF purchase_price ON ticket
 FOR EACH ROW EXECUTE FUNCTION preserve_ticket_purchase_price();
