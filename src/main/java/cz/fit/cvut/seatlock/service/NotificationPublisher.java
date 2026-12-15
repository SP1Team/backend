package cz.fit.cvut.seatlock.service;

import org.jooq.DSLContext;
import java.time.LocalDateTime;
import java.util.UUID;

/** Reusable, transactional inbox writer. The caller supplies a durable business-event key. */
public final class NotificationPublisher {
    private NotificationPublisher() {}

    public static boolean publish(DSLContext dsl, UUID recipient, String eventKey, String type, String title,
            String message, String entityType, UUID entityId, String link, LocalDateTime createdAt) {
        return dsl.execute("insert into notification(id,user_id,type,title,message,entity_type,entity_id,link,created_at,dedupe_key) values(?,?,?,?,?,?,?,?,?,?) on conflict(user_id,dedupe_key) do nothing",
                UUID.randomUUID(),recipient,type,title,message,entityType,entityId,link,createdAt,eventKey) == 1;
    }

    static void auction(DSLContext dsl, UUID recipient, UUID auction, String eventKey, String type,
            String title, String message, LocalDateTime now) {
        publish(dsl,recipient,eventKey,type,title,message,"AUCTION",auction,"/auctions/"+auction,now);
    }
}
