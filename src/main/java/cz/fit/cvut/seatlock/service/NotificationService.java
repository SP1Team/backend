package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.AuctionException;
import org.jooq.DSLContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.UUID;

@Service
@Transactional
public class NotificationService {
    private final DSLContext dsl;
    public NotificationService(DSLContext dsl) { this.dsl = dsl; }

    @Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public NotificationPage history(UUID user,int page,int size) {
        requireUser(user);
        if(page<0 || size<1 || size>100 || page>Integer.MAX_VALUE/size)
            throw new AuctionException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Invalid page or size (1..100)");
        var state=counts(user); long total=state[0];
        var items=dsl.fetch("select id,type,title,message,created_at,read_at,entity_type,entity_id,link from notification where user_id=? order by created_at desc,id desc limit ? offset ?",user,size,page*size)
                .map(r -> new NotificationResponse(r.get(0,UUID.class),r.get(1,String.class),r.get(2,String.class),r.get(3,String.class),
                        instant(r.get(4,LocalDateTime.class)),r.get(5)!=null,instant(r.get(5,LocalDateTime.class)),r.get(6,String.class),r.get(7,UUID.class),r.get(8,String.class)));
        return new NotificationPage(items,total,(total+size-1)/size,page,size,state[1],revision(state));
    }
    @Transactional(readOnly=true)
    public NotificationState state(UUID user) {
        requireUser(user); var counts=counts(user); return new NotificationState(counts[1],revision(counts));
    }
    public NotificationState read(UUID user,UUID id) {
        requireUser(user);
        if(dsl.execute("update notification set read_at=coalesce(read_at,timezone('UTC',clock_timestamp())) where id=? and user_id=?",id,user)==0)
            throw new AuctionException(HttpStatus.NOT_FOUND,"NOTIFICATION_NOT_FOUND","Notification not found");
        return state(user);
    }
    public NotificationState readAll(UUID user) {
        requireUser(user);
        dsl.execute("update notification set read_at=timezone('UTC',clock_timestamp()) where user_id=? and read_at is null",user);
        return state(user);
    }
    private long[] counts(UUID user) {
        var row=dsl.fetchOne("select count(*),count(*) filter(where read_at is null) from notification where user_id=?",user);
        return new long[]{row.get(0,Long.class),row.get(1,Long.class)};
    }
    // Inserts and reads are monotonic: this pair changes on every visible inbox mutation,
    // without sequence/commit-order races or per-recipient counter locks across auctions.
    private String revision(long[] counts) { return counts[0]+":"+counts[1]; }
    private void requireUser(UUID user) {
        if(user==null || !dsl.fetchExists(org.jooq.impl.DSL.table("app_user"),org.jooq.impl.DSL.field("id").eq(user)))
            throw new AuctionException(HttpStatus.UNAUTHORIZED,"UNAUTHORIZED","Authentication is required");
    }
    private static Instant instant(LocalDateTime value) { return value==null?null:value.toInstant(ZoneOffset.UTC); }
}
