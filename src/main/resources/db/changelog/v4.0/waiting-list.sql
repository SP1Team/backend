CREATE TABLE waiting_list_subscription (
 user_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
 activity_id uuid NOT NULL REFERENCES activity(id) ON DELETE CASCADE,
 status varchar(24) NOT NULL CHECK(status IN ('ACTIVE','LEFT','EVENT_ENDED','EVENT_CANCELLED')),
 joined_at timestamp NOT NULL, updated_at timestamp NOT NULL,
 availability_cursor varchar(64) NOT NULL DEFAULT '0-0' CHECK(availability_cursor ~ '^[0-9]+-[0-9]+$'),
 PRIMARY KEY(user_id,activity_id));
CREATE INDEX idx_waiting_list_active ON waiting_list_subscription(activity_id,user_id) WHERE status='ACTIVE';
CREATE INDEX idx_waiting_list_mine ON waiting_list_subscription(user_id,updated_at DESC,activity_id);
CREATE TABLE waiting_list_delivery (event_key varchar(160) PRIMARY KEY, processed_at timestamp NOT NULL DEFAULT timezone('UTC',clock_timestamp()));

-- Lifecycle changes and all application writers use the same event row lock.
CREATE FUNCTION waiting_list_lifecycle() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 UPDATE waiting_list_subscription SET status=CASE WHEN NEW.cancelled_at IS NOT NULL THEN 'EVENT_CANCELLED' ELSE 'EVENT_ENDED' END,
  updated_at=timezone('UTC',clock_timestamp())
 WHERE activity_id=NEW.id AND status='ACTIVE' AND
  (NEW.cancelled_at IS NOT NULL OR (NEW.date+NEW.end_time) AT TIME ZONE 'Europe/Prague' <= clock_timestamp());
 RETURN NEW;
END $$;
CREATE TRIGGER waiting_list_lifecycle AFTER UPDATE OF cancelled_at,date,end_time ON activity FOR EACH ROW EXECUTE FUNCTION waiting_list_lifecycle();
