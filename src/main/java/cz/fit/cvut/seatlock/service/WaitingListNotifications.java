package cz.fit.cvut.seatlock.service;

import org.jooq.DSLContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.UUID;

/** Legacy transactional writer retained for compatibility; live sources use WaitingListChanges. */
@Service
public class WaitingListNotifications {
    private final DSLContext dsl;
    public WaitingListNotifications(DSLContext dsl) { this.dsl=dsl; }

    /** Call once per durable availability transition, with the subscriber snapshot, in its transaction. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void ticketAvailable(UUID ticketId,UUID availabilityEvent,Collection<UUID> subscribers) {
        if(availabilityEvent==null || subscribers==null) throw new IllegalArgumentException("Availability event and subscribers are required");
        var row=dsl.fetchOne("select t.status,f.activity_id from ticket t join offer f on f.id=t.offer_id where t.id=? for update of t",ticketId);
        if(row==null || !"AVAILABLE".equals(row.get(0,String.class))) throw new IllegalStateException("An available ticket is required");
        var now=dsl.fetchOne("select timezone('UTC',clock_timestamp())").get(0,LocalDateTime.class);
        for(UUID subscriber:subscribers.stream().distinct().sorted().toList())
            NotificationPublisher.publish(dsl,subscriber,"availability:"+availabilityEvent,"WAITING_LIST_TICKET_AVAILABLE",
                    "A ticket is available","A ticket for an event on your waiting list is available.","ACTIVITY",row.get(1,UUID.class),"/event/"+row.get(1,UUID.class)+"/seatmap",now);
    }
}
