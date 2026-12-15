-- Reservations and receipts survive restarts. No external payment or payout is performed.
CREATE TABLE auction_reservation (
 auction_id uuid PRIMARY KEY REFERENCES auction(id), buyer_id uuid NOT NULL REFERENCES app_user(id),
 token uuid NOT NULL, expires_at timestamp NOT NULL, created_at timestamp NOT NULL,
 CHECK(expires_at > created_at));
CREATE TABLE auction_sale (
 auction_id uuid PRIMARY KEY REFERENCES auction(id), ticket_id uuid NOT NULL REFERENCES ticket(id),
 seller_id uuid NOT NULL REFERENCES app_user(id), buyer_id uuid NOT NULL REFERENCES app_user(id),
 seller_order_id uuid NOT NULL REFERENCES app_order(id), buyer_order_id uuid NOT NULL UNIQUE REFERENCES app_order(id),
 amount numeric NOT NULL, seller_amount numeric NOT NULL, commission numeric NOT NULL,
 method varchar(16) NOT NULL CHECK(method IN ('WIN','BUY_NOW')), paid_at timestamp NOT NULL,
 CHECK(buyer_id <> seller_id), CHECK(amount > 0 AND amount < 'Infinity'::numeric),
 CHECK(seller_amount >= 0 AND commission >= 0 AND amount = seller_amount + commission));
-- Immutable membership, including each resale; ticket.order_id remains the sole current owner.
CREATE TABLE order_ticket_history (
 order_id uuid NOT NULL REFERENCES app_order(id), ticket_id uuid NOT NULL REFERENCES ticket(id),
 transferred_at timestamp NOT NULL, PRIMARY KEY(order_id,ticket_id));
CREATE TABLE auction_violation (
 auction_id uuid PRIMARY KEY REFERENCES auction(id), user_id uuid NOT NULL REFERENCES app_user(id),
 occurred_at timestamp NOT NULL, reason varchar(64) NOT NULL);
CREATE TABLE auction_restriction (
 id uuid PRIMARY KEY, user_id uuid NOT NULL REFERENCES app_user(id), started_at timestamp NOT NULL,
 ends_at timestamp NOT NULL, reason varchar(64) NOT NULL, CHECK(ends_at > started_at));
CREATE INDEX idx_auction_restriction_user ON auction_restriction(user_id,ends_at);
CREATE INDEX idx_auction_violation_user ON auction_violation(user_id,occurred_at);
CREATE TABLE auction_payment_incident (
 auction_id uuid NOT NULL REFERENCES auction(id), buyer_id uuid NOT NULL REFERENCES app_user(id),
 confirmed_at timestamp NOT NULL, reason varchar(128) NOT NULL, PRIMARY KEY(auction_id,buyer_id));
CREATE TABLE auction_restriction_reversal (
 restriction_id uuid PRIMARY KEY REFERENCES auction_restriction(id), reversed_at timestamp NOT NULL,
 reason varchar(128) NOT NULL);
CREATE TABLE auction_notification (
 id uuid PRIMARY KEY, user_id uuid NOT NULL REFERENCES app_user(id), auction_id uuid NOT NULL REFERENCES auction(id),
 type varchar(32) NOT NULL, message varchar(512) NOT NULL, created_at timestamp NOT NULL, read_at timestamp,
 UNIQUE(user_id,auction_id,type));
CREATE INDEX idx_auction_notification_user ON auction_notification(user_id,created_at);
CREATE TRIGGER preserve_auction_sale BEFORE UPDATE OR DELETE ON auction_sale
 FOR EACH ROW EXECUTE FUNCTION preserve_auction_bid();
CREATE TRIGGER preserve_order_ticket_history BEFORE UPDATE OR DELETE ON order_ticket_history
 FOR EACH ROW EXECUTE FUNCTION preserve_auction_bid();
CREATE TRIGGER preserve_auction_violation BEFORE UPDATE OR DELETE ON auction_violation
 FOR EACH ROW EXECUTE FUNCTION preserve_auction_bid();
CREATE TRIGGER preserve_auction_restriction BEFORE UPDATE OR DELETE ON auction_restriction
 FOR EACH ROW EXECUTE FUNCTION preserve_auction_bid();
