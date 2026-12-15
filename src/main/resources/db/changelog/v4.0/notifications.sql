CREATE TABLE notification (
 id uuid PRIMARY KEY, user_id uuid NOT NULL REFERENCES app_user(id), type varchar(64) NOT NULL,
 title varchar(160) NOT NULL, message varchar(1000) NOT NULL, created_at timestamp NOT NULL,
 read_at timestamp, entity_type varchar(32) NOT NULL, entity_id uuid NOT NULL,
 link varchar(256) NOT NULL CHECK(link LIKE '/%' AND link NOT LIKE '//%'),
 dedupe_key varchar(256) NOT NULL, UNIQUE(user_id,dedupe_key));
CREATE INDEX idx_notification_history ON notification(user_id,created_at DESC,id DESC);
CREATE INDEX idx_notification_unread ON notification(user_id) WHERE read_at IS NULL;

-- Keep IDs, dates, read status and event keys. No replay of historical business events.
INSERT INTO notification(id,user_id,type,title,message,created_at,read_at,entity_type,entity_id,link,dedupe_key)
 SELECT id,user_id,type,initcap(replace(type,'_',' ')),message,created_at,read_at,'AUCTION',auction_id,
 '/auctions/' || auction_id,'legacy:' || auction_id || ':' || type FROM auction_notification;

-- Old API and payment writers continue to work, including during rolling updates.
CREATE FUNCTION bridge_auction_notification() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP='INSERT' THEN
  INSERT INTO notification(id,user_id,type,title,message,created_at,read_at,entity_type,entity_id,link,dedupe_key)
   VALUES(NEW.id,NEW.user_id,NEW.type,initcap(replace(NEW.type,'_',' ')),NEW.message,NEW.created_at,NEW.read_at,
    'AUCTION',NEW.auction_id,'/auctions/' || NEW.auction_id,'legacy:' || NEW.auction_id || ':' || NEW.type)
   ON CONFLICT(user_id,dedupe_key) DO NOTHING;
 ELSE
  UPDATE notification SET read_at=NEW.read_at WHERE id=NEW.id AND read_at IS DISTINCT FROM NEW.read_at;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER bridge_auction_notification AFTER INSERT OR UPDATE OF read_at ON auction_notification
 FOR EACH ROW EXECUTE FUNCTION bridge_auction_notification();
