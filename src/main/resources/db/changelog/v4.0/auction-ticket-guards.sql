-- A ticket remains sold and owned through its existing paid order. No duplicate owner column.
CREATE UNIQUE INDEX uq_auction_unfinished_ticket ON auction(ticket_id)
    WHERE status IN ('ACTIVE', 'AWAITING_PAYMENT', 'BUY_NOW_PENDING');

-- PostgreSQL NUMERIC also accepts special, nonmonetary values.
ALTER TABLE auction ADD CONSTRAINT ck_auction_finite_prices CHECK (
    original_price < 'Infinity'::numeric AND starting_price < 'Infinity'::numeric
    AND current_price < 'Infinity'::numeric AND minimum_increment < 'Infinity'::numeric
    AND (maximum_price IS NULL OR maximum_price < 'Infinity'::numeric)
    AND (buy_now_price IS NULL OR buy_now_price < 'Infinity'::numeric));
ALTER TABLE auction_bid ADD CONSTRAINT ck_auction_bid_finite_amount CHECK (amount < 'Infinity'::numeric);
ALTER TABLE auto_bid ADD CONSTRAINT ck_auto_bid_finite_amount CHECK (maximum_amount < 'Infinity'::numeric);

CREATE FUNCTION guard_auction() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    locked_ticket ticket%ROWTYPE;
    locked_order app_order%ROWTYPE;
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Auction history cannot be deleted' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'UPDATE' AND (NEW.id IS DISTINCT FROM OLD.id
            OR NEW.ticket_id IS DISTINCT FROM OLD.ticket_id OR NEW.seller_id IS DISTINCT FROM OLD.seller_id) THEN
        RAISE EXCEPTION 'Auction ticket and seller are immutable' USING ERRCODE = '23514';
    END IF;
    -- This row lock serializes auction creation with ticket changes, including direct SQL.
    SELECT * INTO locked_ticket FROM ticket WHERE id = NEW.ticket_id FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Auction ticket does not exist' USING ERRCODE = '23503';
    END IF;
    SELECT * INTO locked_order FROM app_order WHERE id = locked_ticket.order_id FOR UPDATE;
    IF TG_OP = 'INSERT' OR NEW.status IN ('ACTIVE','AWAITING_PAYMENT','BUY_NOW_PENDING')
            OR OLD.status IN ('ACTIVE','AWAITING_PAYMENT','BUY_NOW_PENDING') THEN
        IF locked_ticket.status <> 'SOLD' OR locked_order.status <> 'PAID'
                OR locked_order.user_id IS DISTINCT FROM NEW.seller_id THEN
            RAISE EXCEPTION 'Auction requires a sold, paid ticket owned by its seller' USING ERRCODE = '23514';
        END IF;
    END IF;
    IF NEW.status IN ('ACTIVE','AWAITING_PAYMENT','BUY_NOW_PENDING')
            AND (TG_OP = 'INSERT' OR OLD.status NOT IN ('ACTIVE','AWAITING_PAYMENT','BUY_NOW_PENDING')) THEN
        -- A row lock alone leaves no new MVCC version. An older REPEATABLE READ snapshot
        -- could then miss this auction in the ticket/order guard. These unchanged writes
        -- force such a mutation to fail serialization, without changing business fields.
        UPDATE ticket SET status = status WHERE id = locked_ticket.id;
        UPDATE app_order SET status = status WHERE id = locked_order.id;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER guard_auction BEFORE INSERT OR UPDATE OR DELETE ON auction
    FOR EACH ROW EXECUTE FUNCTION guard_auction();

CREATE FUNCTION guard_auction_ticket() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.status IS NOT DISTINCT FROM OLD.status
            AND NEW.order_id IS NOT DISTINCT FROM OLD.order_id AND NEW.seat_id IS NOT DISTINCT FROM OLD.seat_id
            AND NEW.offer_id IS NOT DISTINCT FROM OLD.offer_id AND NEW.id IS NOT DISTINCT FROM OLD.id THEN
        RETURN NEW;
    END IF;
    IF EXISTS (SELECT 1 FROM auction WHERE ticket_id = OLD.id
            AND status IN ('ACTIVE','AWAITING_PAYMENT','BUY_NOW_PENDING')) THEN
        RAISE EXCEPTION 'Ticket is locked by an unfinished auction' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER guard_auction_ticket BEFORE UPDATE OR DELETE ON ticket
    FOR EACH ROW EXECUTE FUNCTION guard_auction_ticket();

CREATE FUNCTION guard_auction_order() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.user_id IS NOT DISTINCT FROM OLD.user_id AND NEW.status IS NOT DISTINCT FROM OLD.status THEN
        RETURN NEW;
    END IF;
    IF EXISTS (SELECT 1 FROM ticket t JOIN auction a ON a.ticket_id = t.id
            WHERE t.order_id = OLD.id AND a.status IN ('ACTIVE','AWAITING_PAYMENT','BUY_NOW_PENDING')) THEN
        RAISE EXCEPTION 'Ticket owner and paid order are locked by an unfinished auction' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER guard_auction_order BEFORE UPDATE OF user_id, status ON app_order
    FOR EACH ROW EXECUTE FUNCTION guard_auction_order();

CREATE FUNCTION preserve_auction_bid() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Auction bid history is append-only' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER preserve_auction_bid BEFORE UPDATE OR DELETE ON auction_bid
    FOR EACH ROW EXECUTE FUNCTION preserve_auction_bid();
