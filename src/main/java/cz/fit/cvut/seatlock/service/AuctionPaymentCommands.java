package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.AuctionPaymentRequest;
import cz.fit.cvut.seatlock.dto.AuctionResponse;
import lombok.extern.slf4j.Slf4j;
import org.jooq.DSLContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;

/** Records a confirmed server processing failure only after the payment transaction has rolled back. */
@Service
@Slf4j
public class AuctionPaymentCommands {
    private final AuctionService auctions;
    private final DSLContext dsl;
    private final TransactionTemplate transactions;
    public AuctionPaymentCommands(AuctionService auctions, DSLContext dsl, PlatformTransactionManager manager) {
        this.auctions=auctions; this.dsl=dsl; this.transactions=new TransactionTemplate(manager);
    }
    public AuctionResponse pay(UUID actor, UUID key, UUID id, AuctionPaymentRequest input) {
        java.time.LocalDateTime attemptedAt = dsl.select(org.jooq.impl.DSL.field("timezone('UTC',clock_timestamp())",java.time.LocalDateTime.class)).fetchSingle(0,java.time.LocalDateTime.class);
        try { return auctions.pay(actor,key,id,input); }
        catch (org.jooq.exception.DataAccessException | org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException failure) {
            try {
                transactions.executeWithoutResult(status -> {
                    // Validate the persisted obligation; a caller cannot exempt a foreign or late payment.
                    dsl.fetch("select id from auction where id=? for update",id);
                    dsl.fetch("select id from app_user where id=? for no key update",actor);
                    int confirmed = dsl.execute("insert into auction_payment_incident(auction_id,buyer_id,confirmed_at,reason) " +
                            "select a.id,?,timezone('UTC',clock_timestamp()),'SYSTEM_PAYMENT_PROCESSING_FAILURE' from auction a " +
                            "where a.id=? and a.status in ('AWAITING_PAYMENT','PAYMENT_EXPIRED') and a.winner_id=? and a.payment_deadline>? and ?::uuid is null " +
                            "on conflict do nothing",actor,id,actor,attemptedAt,input == null ? null : input.reservationId());
                    if (confirmed > 0 && dsl.fetchExists(org.jooq.impl.DSL.table("auction_violation"),org.jooq.impl.DSL.field("auction_id").eq(id))) {
                        var eligibility = auctions.eligibility(actor);
                        new AuctionPaymentLedger(dsl).reconcileRestriction(actor,id,
                                java.time.LocalDateTime.ofInstant(eligibility.serverTime(),java.time.ZoneOffset.UTC),eligibility.threshold(),eligibility.banDays());
                    }
                });
            } catch (RuntimeException recordingFailure) {
                // A total database outage cannot durably record its own incident; operational reconciliation is required.
                log.error("Unable to persist payment-processing incident for auction {}",id);
                failure.addSuppressed(recordingFailure);
            }
            throw failure;
        }
    }
}
