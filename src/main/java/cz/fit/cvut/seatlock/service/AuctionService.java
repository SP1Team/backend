package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.Auction;
import cz.fit.cvut.seatlock.domain.AuctionBid;
import cz.fit.cvut.seatlock.domain.AutoBid;
import cz.fit.cvut.seatlock.domain.Ticket;
import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.domain.enums.AuctionBidType;
import cz.fit.cvut.seatlock.domain.enums.AuctionStatus;
import cz.fit.cvut.seatlock.domain.enums.AutoBidStatus;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.*;
import cz.fit.cvut.seatlock.repository.AuctionRepository;
import cz.fit.cvut.seatlock.repository.AuctionBidRepository;
import cz.fit.cvut.seatlock.repository.AutoBidRepository;
import org.jooq.*;
import org.jooq.conf.Settings;
import org.jooq.impl.DSL;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.time.Instant;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

import static cz.fit.cvut.seatlock.generated.Tables.*;

@Service
@Transactional(noRollbackFor = AuctionException.class)
public class AuctionService {
    private final DSLContext dsl;
    private final AuctionRepository auctions;
    private final AuctionBidRepository bids;
    private final AutoBidRepository autoBids;
    private final AuctionPaymentLedger ledger;
    @org.springframework.beans.factory.annotation.Value("${seatlock.auctions.unpaid-win-threshold:3}")
    private int unpaidWinThreshold = 3;
    @org.springframework.beans.factory.annotation.Value("${seatlock.auctions.restriction-days:7}")
    private int restrictionDays = 7;
    @org.springframework.beans.factory.annotation.Value("${seatlock.notifications.auction-ending-minutes:10}")
    private int endingMinutes = 10;
    @org.springframework.beans.factory.annotation.Value("${seatlock.notifications.payment-expiring-minutes:10}")
    private int paymentReminderMinutes = 10;

    public AuctionService(DSLContext dsl, AuctionRepository auctions, AuctionBidRepository bids, AutoBidRepository autoBids) {
        // Command fingerprints and the set of participating accounts are private too.
        this.dsl = DSL.using(dsl.configuration().derive(((Settings) dsl.settings().clone()).withExecuteLogging(false)));
        this.auctions = auctions;
        this.bids = bids;
        this.autoBids = autoBids;
        this.ledger = new AuctionPaymentLedger(this.dsl);
    }

    @jakarta.annotation.PostConstruct
    void validatePaymentPolicy() {
        if (unpaidWinThreshold < 1 || restrictionDays < 1 || endingMinutes < 1 || paymentReminderMinutes < 1) throw new IllegalArgumentException("Auction unpaid-win threshold and restriction days must be positive");
    }

    public AuctionResponse reserveBuyNow(UUID actor, UUID key, UUID id) {
        Auction auction = locked(id);
        requireAllowed(actor);
        requireKey(key);
        if (replay(actor,key,"RESERVE_BUY_NOW",id.toString()) != null) return response(auction,actor);
        LocalDateTime now = now(); settle(auction,now);
        if (auction.getSeller().getId().equals(actor)) throw conflict("SELF_BUY_FORBIDDEN","You cannot buy your own ticket");
        if (auction.getStatus() != AuctionStatus.ACTIVE) throw conflict("AUCTION_CLOSED","Auction is unavailable for Buy Now");
        LocalDateTime expires = now.plusMinutes(10).isBefore(auction.getEndsAt()) ? now.plusMinutes(10) : auction.getEndsAt();
        ledger.reserve(id,actor,UUID.randomUUID(),now,expires);
        auction.setStatus(AuctionStatus.BUY_NOW_PENDING); auctions.save(auction);
        remember(actor,key,"RESERVE_BUY_NOW",id.toString(),id,null);
        return response(auction,actor);
    }

    public AuctionResponse cancelBuyNow(UUID actor, UUID key, UUID id, AuctionPaymentRequest input) {
        Auction auction = locked(id); requireIdentity(actor); requireKey(key);
        dsl.select(APP_USER.ID).from(APP_USER).where(APP_USER.ID.eq(actor)).forNoKeyUpdate().fetchSingle();
        String fingerprint = id + ":" + (input == null ? null : input.reservationId());
        if (replay(actor,key,"CANCEL_BUY_NOW",fingerprint) != null) return response(auction,actor);
        settle(auction,now());
        requireReservation(auction,actor,input);
        ledger.release(id); auction.setStatus(AuctionStatus.ACTIVE); auctions.save(auction);
        settle(auction,now());
        remember(actor,key,"CANCEL_BUY_NOW",fingerprint,id,null);
        return response(auction,actor);
    }

    /** Local checkout command. Receipt, ownership and order are committed in this transaction. */
    public AuctionResponse pay(UUID actor, UUID key, UUID id, AuctionPaymentRequest input) {
        Auction auction = locked(id); requireIdentity(actor); requireKey(key);
        // Serialize keys and account sanctions across different auctions as well.
        dsl.select(APP_USER.ID).from(APP_USER).where(APP_USER.ID.in(actor,auction.getSeller().getId()))
                .orderBy(APP_USER.ID.asc()).forNoKeyUpdate().fetch();
        String fingerprint = id + ":" + (input == null ? null : input.reservationId());
        if (replay(actor,key,"PAY",fingerprint) != null) return response(auction,actor);
        var receipt = ledger.sale(id);
        if (receipt != null) {
            if (!actor.equals(receipt.buyer())) throw missing();
            remember(actor,key,"PAY",fingerprint,id,null); return response(auction,actor);
        }
        LocalDateTime now = now(); settle(auction,now);
        boolean buyNow = auction.getStatus() == AuctionStatus.BUY_NOW_PENDING;
        if (buyNow) requireReservation(auction,actor,input);
        else if (auction.getWinner() == null || !actor.equals(auction.getWinner().getId())) throw missing();
        else if (auction.getStatus() != AuctionStatus.AWAITING_PAYMENT)
            throw conflict("PAYMENT_EXPIRED","Payment is no longer available");
        if (!buyNow && input != null && input.reservationId() != null) throw conflict("RESERVATION_MISMATCH","Reservation is no longer current");
        var ticket = dsl.selectFrom(TICKET).where(TICKET.ID.eq(auction.getTicket().getId())).forUpdate().fetchSingle();
        var oldOrder = dsl.selectFrom(APP_ORDER).where(APP_ORDER.ID.eq(ticket.getOrderId())).forUpdate().fetchSingle();
        if (!"SOLD".equals(ticket.getStatus()) || !"PAID".equals(oldOrder.getStatus()) || !auction.getSeller().getId().equals(oldOrder.getUserId()))
            throw conflict("TICKET_NOT_ELIGIBLE","Ticket is no longer available");
        var event = dsl.select(ACTIVITY.ID,ACTIVITY.CANCELLED_AT).from(OFFER).join(ACTIVITY).on(OFFER.ACTIVITY_ID.eq(ACTIVITY.ID))
                .where(OFFER.ID.eq(ticket.getOfferId())).forUpdate().of(ACTIVITY).fetchSingle();
        if (event.get(ACTIVITY.CANCELLED_AT) != null) throw conflict("EVENT_CANCELLED","Event is cancelled");
        // Any ticket/event lock may have waited beyond a payment or reservation deadline.
        now = now(); settle(auction,now);
        if (buyNow) requireReservation(auction,actor,input);
        else if (auction.getStatus() != AuctionStatus.AWAITING_PAYMENT) throw conflict("PAYMENT_EXPIRED","Payment deadline has expired");
        BigDecimal amount = buyNow ? auction.getBuyNowPrice() : auction.getCurrentPrice();
        BigDecimal sellerAmount = buyNow ? ratio(auction.getOriginalPrice(),"1.50") : amount;
        BigDecimal commission = amount.subtract(sellerAmount);
        UUID newOrder = UUID.randomUUID();
        dsl.insertInto(APP_ORDER).set(APP_ORDER.ID,newOrder).set(APP_ORDER.USER_ID,actor).set(APP_ORDER.STATUS,"PAID")
                .set(APP_ORDER.CREATED_AT,now).set(APP_ORDER.TOTAL_PRICE,amount).execute();
        // Complete before moving the ticket so the existing unfinished-ticket guards remain authoritative.
        auction.setStatus(AuctionStatus.COMPLETED); auction.setWinner(user(actor)); auction.setCompletedAt(now);
        auctions.save(auction);
        dsl.execute("insert into order_ticket_history(order_id,ticket_id,transferred_at) values(?,?,?)",oldOrder.getId(),ticket.getId(),now);
        dsl.update(TICKET).set(TICKET.ORDER_ID,newOrder).where(TICKET.ID.eq(ticket.getId())).execute();
        dsl.execute("insert into auction_sale(auction_id,ticket_id,seller_id,buyer_id,seller_order_id,buyer_order_id,amount,seller_amount,commission,method,paid_at) values(?,?,?,?,?,?,?,?,?,?,?)",
                id,ticket.getId(),auction.getSeller().getId(),actor,oldOrder.getId(),newOrder,amount,sellerAmount,commission,buyNow ? "BUY_NOW" : "WIN",now);
        ledger.release(id); autoBids.deactivateAll(id,now);
        ledger.notify(actor,id,"AUCTION_SOLD","Your payment is recorded. The ticket is available in your order.",now);
        ledger.notify(auction.getSeller().getId(),id,"AUCTION_SOLD","Your ticket was sold. The local sale is recorded.",now);
        if (buyNow) {
            var participants = dsl.select(AUCTION_BID.USER_ID).from(AUCTION_BID).where(AUCTION_BID.AUCTION_ID.eq(id))
                    .union(dsl.select(AUTO_BID.USER_ID).from(AUTO_BID).where(AUTO_BID.AUCTION_ID.eq(id))).fetch(0,UUID.class);
            for (UUID participant : participants) if (!participant.equals(actor) && !participant.equals(auction.getSeller().getId()))
                ledger.notify(participant,id,"BUY_NOW_COMPLETED","This auction ended with Buy Now.",now);
        }
        remember(actor,key,"PAY",fingerprint,id,null);
        return response(auction,actor);
    }

    private AuctionPaymentLedger.Reservation requireReservation(Auction a, UUID actor, AuctionPaymentRequest input) {
        var reservation = ledger.reservation(a.getId());
        if (a.getStatus() != AuctionStatus.BUY_NOW_PENDING || reservation == null || !actor.equals(reservation.buyer())
                || input == null || !reservation.token().equals(input.reservationId()))
            throw conflict("RESERVATION_MISMATCH","Reservation is no longer current or belongs to another buyer");
        return reservation;
    }
    public AuctionEligibility eligibility(UUID actor) {
        requireIdentity(actor); return ledger.eligibility(actor,now(),unpaidWinThreshold,restrictionDays);
    }
    public AuctionPage<AuctionNotification> notifications(UUID actor,int page,int size) {
        requireIdentity(actor); validatePage(page,size);
        long total = dsl.fetchOne("select count(*) from auction_notification where user_id=?",actor).get(0,Long.class);
        var items = dsl.fetch("select a.id,a.auction_id,a.type,a.message,a.created_at,n.read_at from auction_notification a join notification n on n.id=a.id where a.user_id=? order by a.created_at desc,a.id limit ? offset ?",actor,size,page*size)
                .map(r -> new AuctionNotification(r.get(0,UUID.class),r.get(1,UUID.class),r.get(2,String.class),r.get(3,String.class),instant(r.get(4,LocalDateTime.class)),instant(r.get(5,LocalDateTime.class))));
        return new AuctionPage<>(items,total,page,size);
    }
    public void readNotification(UUID actor,UUID id) {
        requireIdentity(actor);
        if (dsl.execute("update notification set read_at=coalesce(read_at,?) where id=? and user_id=? and exists(select 1 from auction_notification a where a.id=notification.id)",now(),id,actor) == 0) throw missing();
    }
    private void requireIdentity(UUID actor) {
        if (actor == null || !dsl.fetchExists(APP_USER,APP_USER.ID.eq(actor))) throw unauthorized();
    }
    private static void requireKey(UUID key) { if (key == null) throw invalid("Idempotency-Key is required"); }

    public AuctionResponse create(UUID actor, UUID key, CreateAuctionRequest request) {
        requireAllowed(actor);
        if (key == null || request == null || request.ticketId() == null || request.durationSeconds() == null
                || request.durationSeconds() <= 0 || request.durationSeconds() > 86400)
            throw invalid("Duration must be between 1 and 86400 seconds");
        String fingerprint = request.ticketId() + ":" + request.durationSeconds();
        var replay = replay(actor, key, "CREATE", fingerprint);
        if (replay != null) return response(required(replay.getAuctionId()), actor);
        var ticket = dsl.selectFrom(TICKET).where(TICKET.ID.eq(request.ticketId())).forUpdate().fetchOne();
        if (ticket == null) throw missing();
        var order = dsl.selectFrom(APP_ORDER).where(APP_ORDER.ID.eq(ticket.getOrderId())).forUpdate().fetchOne();
        if (order == null || !actor.equals(order.getUserId())) throw missing();
        if (!"SOLD".equals(ticket.getStatus()) || !"PAID".equals(order.getStatus()))
            throw conflict("TICKET_NOT_ELIGIBLE", "A paid, valid and unused ticket is required");
        if (auctions.findUnfinishedByTicketId(ticket.getId()).isPresent())
            throw conflict("TICKET_ON_AUCTION", "Ticket already has an unfinished auction");
        var offer = dsl.selectFrom(OFFER).where(OFFER.ID.eq(ticket.getOfferId())).fetchOne();
        if (offer == null) throw conflict("TICKET_NOT_ELIGIBLE", "Ticket event is unavailable");
        var event = dsl.selectFrom(ACTIVITY).where(ACTIVITY.ID.eq(offer.getActivityId())).forUpdate().fetchOne();
        LocalDateTime now = now();
        if (event == null || event.getCancelledAt() != null)
            throw conflict("EVENT_CANCELLED", "Event is cancelled or unavailable");
        LocalDateTime end = AuctionTiming.endAt(now, LocalDateTime.of(event.getDate(), event.getStartTime()), request.durationSeconds());
        BigDecimal price = ticket.getPurchasePrice();
        if (price == null) throw conflict("ORIGINAL_PRICE_UNAVAILABLE", "Historical purchase price is unavailable");
        if (price.signum() <= 0) throw conflict("TICKET_NOT_ELIGIBLE", "A positive purchase price is required");
        Auction auction = new Auction();
        Ticket ref = new Ticket(); ref.setId(ticket.getId()); auction.setTicket(ref);
        auction.setSeller(user(actor)); auction.setOriginalPrice(price);
        auction.setStartingPrice(ratio(price, "0.90")); auction.setCurrentPrice(auction.getStartingPrice());
        auction.setMinimumIncrement(ratio(price, "0.01")); auction.setMaximumPrice(ratio(price, "1.50"));
        auction.setBuyNowPrice(ratio(price, "1.75")); auction.setCreatedAt(now); auction.setEndsAt(end);
        auction.setStatus(AuctionStatus.ACTIVE);
        auction = auctions.save(auction);
        remember(actor, key, "CREATE", fingerprint, auction.getId(), null);
        WaitingListChanges.auction(dsl,event.getId(),auction.getId(),actor,now);
        return response(auction, actor);
    }

    public AuctionBidResponse bid(UUID actor, UUID key, UUID id, PlaceAuctionBidRequest request) {
        Auction auction = lockForBidding(actor, id);
        BigDecimal amount = request == null ? null : request.amount();
        String fingerprint = amountFingerprint(id, key, amount);
        var replay = replay(actor, key, "BID", fingerprint);
        if (replay != null) return bidResponse(dsl.selectFrom(AUCTION_BID).where(AUCTION_BID.ID.eq(replay.getBidId())).fetchSingle(), actor);
        LocalDateTime now = requireOpen(auction, actor);
        if (!inRange(auction, amount))
            throw conflict("BID_OUT_OF_RANGE", "Bid is outside the permitted range");
        AuctionBid bid = place(auction, user(actor), amount, AuctionBidType.MANUAL, now);
        resolveBidding(auction, now);
        remember(actor, key, "BID", fingerprint, id, bid.getId());
        return new AuctionBidResponse(bid.getId(), id, amount, instant(now), true, bid.getType(), bidderLabels(id).get(actor));
    }

    public AutoBidResponse myAutoBid(UUID actor, UUID id) {
        if (actor == null) throw unauthorized();
        return settledSetting(locked(id), actor);
    }

    public AutoBidResponse setAutoBid(UUID actor, UUID key, UUID id, SetAutoBidRequest request) {
        Auction auction = lockForBidding(actor, id);
        BigDecimal amount = request == null ? null : request.maximumAmount();
        String fingerprint = amountFingerprint(id, key, amount);
        if (replay(actor, key, "SET_AUTO_BID", fingerprint) != null) return settledSetting(auction, actor);
        LocalDateTime now = requireOpen(auction, actor);
        var setting = autoBids.findByAuctionAndUserId(id, actor).orElseGet(AutoBid::new);
        if (setting.getStatus() == AutoBidStatus.ACTIVE && amount.compareTo(setting.getMaximumAmount()) <= 0)
            throw conflict("AUTO_BID_NOT_INCREASED", "An enabled automatic limit can only be increased");
        if (!inRange(auction, amount))
            throw conflict("AUTO_BID_OUT_OF_RANGE", "Automatic limit is outside the permitted range");

        setting.setAuction(auction);
        setting.setUser(user(actor));
        setting.setStatus(AutoBidStatus.ACTIVE);
        setting.setMaximumAmount(amount);
        setting.setUpdatedAt(autoBids.nextUpdateTime(id, now));
        if (setting.getId() == null) setting.setCreatedAt(setting.getUpdatedAt());
        autoBids.save(setting);
        resolveBidding(auction, now);
        remember(actor, key, "SET_AUTO_BID", fingerprint, id, null);
        return ownSetting(auction, actor);
    }

    public AutoBidResponse disableAutoBid(UUID actor, UUID key, UUID id) {
        Auction auction = locked(id);
        requireAllowed(actor);
        if (key == null) throw invalid("Idempotency-Key is required");
        if (replay(actor, key, "DISABLE_AUTO_BID", id.toString()) != null) return settledSetting(auction, actor);
        LocalDateTime now = requireOpen(auction, actor);
        autoBids.findByAuctionAndUserId(id, actor).filter(b -> b.getStatus() == AutoBidStatus.ACTIVE).ifPresent(setting -> {
            setting.setStatus(AutoBidStatus.INACTIVE);
            setting.setUpdatedAt(autoBids.nextUpdateTime(id, now));
            autoBids.save(setting);
        });
        remember(actor, key, "DISABLE_AUTO_BID", id.toString(), id, null);
        return ownSetting(auction, actor);
    }

    private AutoBidResponse settledSetting(Auction auction, UUID actor) {
        settle(auction, now());
        return ownSetting(auction, actor);
    }

    private AutoBidResponse ownSetting(Auction auction, UUID actor) {
        var setting = autoBids.findByAuctionAndUserId(auction.getId(), actor).orElse(null);
        boolean active = auction.getStatus() == AuctionStatus.ACTIVE
                && setting != null && setting.getStatus() == AutoBidStatus.ACTIVE;
        return new AutoBidResponse(auction.getId(), active, active ? setting.getMaximumAmount() : null,
                setting == null ? null : instant(setting.getUpdatedAt()));
    }

    private LocalDateTime requireOpen(Auction auction, UUID actor) {
        LocalDateTime now = now();
        settle(auction, now);
        if (auction.getStatus() != AuctionStatus.ACTIVE) throw conflict("AUCTION_CLOSED", "Auction is not open for bidding");
        if (auction.getSeller().getId().equals(actor)) throw conflict("SELF_BID_FORBIDDEN", "You cannot bid on your own ticket");
        return now;
    }

    private static BigDecimal nextMinimum(Auction auction) {
        return auction.getCurrentLeader() == null ? auction.getStartingPrice()
                : auction.getCurrentPrice().add(auction.getMinimumIncrement());
    }

    private static boolean inRange(Auction auction, BigDecimal amount) {
        return auction.getMaximumPrice() != null && amount.compareTo(nextMinimum(auction)) >= 0
                && amount.compareTo(auction.getMaximumPrice()) <= 0;
    }

    private void resolveBidding(Auction auction, LocalDateTime now) {
        placeAutomaticResponse(auction, now);
        notifyAutoLimits(auction,now);
        if (auction.getCurrentPrice().compareTo(auction.getMaximumPrice()) == 0) {
            finish(auction, now);
            notifyWinner(auction,now);
            autoBids.deactivateAll(auction.getId(), now);
        }
        auctions.save(auction);
        notifyEndingSoon(auction,now);
    }

    /**
     * A manual bid is already binding, so a response needs a full increment above it.
     * Resolve all competing limits in one step, without writing intermediate private offers.
     */
    private void placeAutomaticResponse(Auction auction, LocalDateTime now) {
        BigDecimal minimum = nextMinimum(auction);
        if (minimum.compareTo(auction.getMaximumPrice()) > 0) return;
        var competitors = autoBids.strongestTwo(auction, minimum);
        if (competitors.isEmpty()) return;

        var strongest = competitors.getFirst();
        boolean leading = auction.getCurrentLeader() != null
                && auction.getCurrentLeader().getId().equals(strongest.getUser().getId());
        if (leading && competitors.size() == 1) return;
        BigDecimal price = competitors.size() == 1 ? minimum : strongest.getMaximumAmount()
                .min(competitors.get(1).getMaximumAmount().add(auction.getMinimumIncrement()));
        place(auction, strongest.getUser(), price, AuctionBidType.AUTOMATIC, now);
    }

    private AuctionBid place(Auction auction, User bidder, BigDecimal amount, AuctionBidType type, LocalDateTime now) {
        AuctionBid bid = new AuctionBid();
        bid.setAuction(auction); bid.setUser(bidder); bid.setAmount(amount);
        bid.setPlacedAt(now); bid.setType(type);
        User previous=auction.getCurrentLeader();
        auction.setCurrentLeader(bidder); auction.setCurrentPrice(amount);
        bid=bids.insert(bid);
        NotificationPublisher.auction(dsl,auction.getSeller().getId(),auction.getId(),"bid:"+bid.getId(),"NEW_BID",
                "New auction bid","A new bid was placed on your auction.",now);
        if(previous!=null && !previous.getId().equals(bidder.getId()))
            NotificationPublisher.auction(dsl,previous.getId(),auction.getId(),"outbid:"+bid.getId(),"OUTBID",
                    "You have been outbid","Another bidder is now leading this auction.",now);
        return bid;
    }

    public AuctionResponse cancel(UUID actor, UUID key, UUID id) {
        Auction auction = locked(id);
        requireAllowed(actor);
        if (key == null) throw invalid("Idempotency-Key is required");
        var replay = replay(actor, key, "CANCEL", id.toString());
        if (replay != null) return response(required(id), actor);
        if (!auction.getSeller().getId().equals(actor)) throw missing();
        LocalDateTime now = now(); settle(auction, now);
        if (auction.getStatus() != AuctionStatus.ACTIVE || auction.getCurrentLeader() != null
                || dsl.fetchExists(AUCTION_BID, AUCTION_BID.AUCTION_ID.eq(id)))
            throw conflict("CANCELLATION_FORBIDDEN", "Only an active auction without bids can be cancelled");
        auction.setStatus(AuctionStatus.CANCELLED); auction.setCompletedAt(now); auctions.save(auction);
        remember(actor, key, "CANCEL", id.toString(), id, null);
        return response(auction, actor);
    }

    public AuctionResponse get(UUID id, UUID viewer) {
        Auction auction = locked(id); settle(auction, now()); return response(auction, viewer);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public AuctionPage<AuctionResponse> list(UUID viewer, String scope, AuctionStatus status, UUID activity,
                                            String query, String sort, int page, int size) {
        return list(viewer, scope, status, activity, query, sort, page, size, AuctionFilters.NONE);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public AuctionPage<AuctionResponse> list(UUID viewer, String scope, AuctionStatus status, UUID activity,
                                            String query, String sort, int page, int size, AuctionFilters filters) {
        validatePage(page, size);
        if (query == null || query.length() > 255) throw invalid("Search must contain at most 255 characters");
        validateFilters(filters);
        if (!"all".equals(scope)) requireIdentity(viewer);
        LocalDateTime snapshotTime = now();
        Field<String> effective = effectiveStatus(snapshotTime);
        Condition participation = participation(viewer, snapshotTime);
        Condition won = AUCTION.WINNER_ID.eq(viewer).or(AUCTION.WINNER_ID.isNull().and(AUCTION.CURRENT_LEADER_ID.eq(viewer))
                .and(effective.in("AWAITING_PAYMENT", "PAYMENT_EXPIRED")));
        Condition condition = switch (scope) {
            case "all" -> status == null ? effective.in("ACTIVE", "BUY_NOW_PENDING") : DSL.noCondition();
            case "mine" -> AUCTION.SELLER_ID.eq(viewer);
            case "participating" -> participation;
            case "won" -> won.and(effective.in("AWAITING_PAYMENT", "PAYMENT_EXPIRED", "COMPLETED"));
            case "awaiting-payment" -> effective.eq("AWAITING_PAYMENT").and(won)
                    .or(effective.eq("BUY_NOW_PENDING").and(ownReservation(viewer, snapshotTime)));
            case "sales-history" -> AUCTION.SELLER_ID.eq(viewer).and(effective.eq("COMPLETED"));
            case "history" -> AUCTION.SELLER_ID.eq(viewer).or(participation)
                    .and(effective.in("COMPLETED", "EXPIRED", "CANCELLED", "PAYMENT_EXPIRED"));
            default -> throw invalid("Unknown auction scope");
        };
        if (status != null) condition = condition.and(effective.eq(status.name()));
        if (activity != null) condition = condition.and(ACTIVITY.ID.eq(activity));
        if (!query.isBlank()) condition = condition.and(ACTIVITY.NAME.containsIgnoreCase(query.trim()));
        if (filters.city() != null && !filters.city().isBlank()) condition = condition.and(HALL.CITY.equalIgnoreCase(filters.city().trim()));
        if (filters.category() != null && !filters.category().isBlank()) condition = condition.and(ACTIVITY_CATEGORY.NAME.equalIgnoreCase(filters.category().trim()));
        if (filters.eventDateFrom() != null) condition = condition.and(ACTIVITY.DATE.ge(filters.eventDateFrom()));
        if (filters.eventDateTo() != null) condition = condition.and(ACTIVITY.DATE.le(filters.eventDateTo()));
        if (filters.minPrice() != null) condition = condition.and(AUCTION.CURRENT_PRICE.ge(filters.minPrice()));
        if (filters.maxPrice() != null) condition = condition.and(AUCTION.CURRENT_PRICE.le(filters.maxPrice()));
        SortField<?> ordering = switch (sort) {
            case "endsAt" -> AUCTION.ENDS_AT.asc();
            case "createdAt" -> AUCTION.CREATED_AT.desc();
            case "priceAsc" -> AUCTION.CURRENT_PRICE.asc();
            case "priceDesc" -> AUCTION.CURRENT_PRICE.desc();
            default -> throw invalid("Unknown auction sort");
        };
        var joined = marketplaceJoin();
        long total = dsl.selectCount().from(joined).where(condition).fetchSingle(0, Long.class);
        var ids = dsl.select(AUCTION.ID).from(joined).where(condition).orderBy(ordering, AUCTION.ID.asc())
                .limit(size).offset(page * size).fetch(AUCTION.ID);
        return new AuctionPage<>(ids.stream().map(id -> response(required(id),viewer,snapshotTime)).toList(), total, page, size);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public AuctionFilterOptions filterOptions() {
        Condition active = effectiveStatus(now()).in("ACTIVE", "BUY_NOW_PENDING");
        var cities = dsl.selectDistinct(HALL.CITY).from(marketplaceJoin()).where(active).and(HALL.CITY.isNotNull())
                .orderBy(HALL.CITY.asc()).fetch(HALL.CITY);
        var categories = dsl.selectDistinct(ACTIVITY_CATEGORY.NAME).from(marketplaceJoin()).where(active)
                .orderBy(ACTIVITY_CATEGORY.NAME.asc()).fetch(ACTIVITY_CATEGORY.NAME);
        return new AuctionFilterOptions(cities, categories);
    }

    private org.jooq.Table<?> marketplaceJoin() {
        return AUCTION.join(TICKET).on(AUCTION.TICKET_ID.eq(TICKET.ID))
                .join(OFFER).on(TICKET.OFFER_ID.eq(OFFER.ID)).join(ACTIVITY).on(OFFER.ACTIVITY_ID.eq(ACTIVITY.ID))
                .join(HALL).on(ACTIVITY.HALL_ID.eq(HALL.ID))
                .join(ACTIVITY_CATEGORY).on(ACTIVITY.ACTIVITY_CATEGORY_ID.eq(ACTIVITY_CATEGORY.ID));
    }

    private Field<String> effectiveStatus(LocalDateTime snapshotTime) {
        return AuctionRepository.effectiveStatus(snapshotTime);
    }

    private Condition ownReservation(UUID viewer, LocalDateTime snapshotTime) {
        return DSL.exists(dsl.selectOne().from(DSL.table("auction_reservation"))
                .where(DSL.field("auction_id",UUID.class).eq(AUCTION.ID)).and(DSL.field("buyer_id",UUID.class).eq(viewer))
                .and(DSL.field("expires_at",LocalDateTime.class).gt(snapshotTime)));
    }

    private Condition participation(UUID viewer, LocalDateTime snapshotTime) {
        if (viewer == null) return DSL.falseCondition();
        return DSL.exists(dsl.selectOne().from(AUCTION_BID).where(AUCTION_BID.AUCTION_ID.eq(AUCTION.ID)).and(AUCTION_BID.USER_ID.eq(viewer)))
                .or(DSL.exists(dsl.selectOne().from(AUTO_BID).where(AUTO_BID.AUCTION_ID.eq(AUCTION.ID)).and(AUTO_BID.USER_ID.eq(viewer))))
                .or(AUCTION.CURRENT_LEADER_ID.eq(viewer)).or(AUCTION.WINNER_ID.eq(viewer))
                .or(ownReservation(viewer, snapshotTime));
    }

    private static void validateFilters(AuctionFilters filters) {
        if (filters == null) throw invalid("Filters are required");
        if (filters.city() != null && filters.city().length() > 255 || filters.category() != null && filters.category().length() > 255)
            throw invalid("City and category must contain at most 255 characters");
        if (filters.eventDateFrom() != null && filters.eventDateTo() != null && filters.eventDateFrom().isAfter(filters.eventDateTo()))
            throw invalid("Invalid event date range");
        for (BigDecimal price : new BigDecimal[]{filters.minPrice(), filters.maxPrice()}) {
            if (price != null && (price.signum() < 0 || price.scale() > 16383 || (long)price.precision() - price.scale() > 131072))
                throw invalid("Invalid current price bound");
        }
        if (filters.minPrice() != null && filters.maxPrice() != null && filters.minPrice().compareTo(filters.maxPrice()) > 0)
            throw invalid("Invalid current price range");
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public AuctionPage<AuctionBidResponse> history(UUID id, UUID viewer, int page, int size) {
        validatePage(page, size); required(id);
        long total = dsl.fetchCount(AUCTION_BID, AUCTION_BID.AUCTION_ID.eq(id));
        var labels = bidderLabels(id);
        var items = dsl.selectFrom(AUCTION_BID).where(AUCTION_BID.AUCTION_ID.eq(id))
                .orderBy(AUCTION_BID.AMOUNT.asc(), AUCTION_BID.PLACED_AT.asc(), AUCTION_BID.ID.asc())
                .limit(size).offset(page * size).fetch(r -> bidResponse(r, viewer, labels));
        return new AuctionPage<>(items, total, page, size);
    }

    public AuctionPage<AuctionTicketResponse> myTickets(UUID viewer, int page, int size) {
        return myTickets(viewer, page, size, null);
    }

    public AuctionPage<AuctionTicketResponse> myTickets(UUID viewer, int page, int size, UUID selectedTicket) {
        validatePage(page, size);
        if (viewer == null) throw new AuctionException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is required");
        var account = dsl.selectFrom(APP_USER).where(APP_USER.ID.eq(viewer)).fetchOne();
        if (account == null) throw new AuctionException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is required");
        LocalDateTime snapshot = now();
        String restriction = ledger.restriction(viewer,snapshot) != null ? "AUCTION_RESTRICTED" : "BANNED".equals(account.getAccountStatus()) ? "ACCOUNT_BANNED"
                : account.getRestrictionSyncedVersion() < account.getRestrictionVersion() ? "RESTRICTION_CHECK_UNAVAILABLE" : null;
        var joined = TICKET.join(APP_ORDER).on(TICKET.ORDER_ID.eq(APP_ORDER.ID))
                .join(OFFER).on(TICKET.OFFER_ID.eq(OFFER.ID)).join(ACTIVITY).on(OFFER.ACTIVITY_ID.eq(ACTIVITY.ID))
                .join(SEAT).on(TICKET.SEAT_ID.eq(SEAT.ID)).join(HALL).on(ACTIVITY.HALL_ID.eq(HALL.ID));
        Field<LocalDateTime> localStart = DSL.field("({0} + {1})", LocalDateTime.class, ACTIVITY.DATE, ACTIVITY.START_TIME);
        Condition condition = APP_ORDER.USER_ID.eq(viewer).and(selectedTicket == null ? localStart.gt(
                snapshot.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Europe/Prague")).toLocalDateTime()) : TICKET.ID.eq(selectedTicket));
        long total = dsl.selectCount().from(joined).where(condition).fetchSingle(0, Long.class);
        var items = dsl.select(TICKET.ID, TICKET.ORDER_ID, TICKET.STATUS, TICKET.PURCHASE_PRICE,
                APP_ORDER.STATUS, OFFER.TYPE, ACTIVITY.ID, ACTIVITY.NAME, ACTIVITY.DATE, ACTIVITY.START_TIME,
                ACTIVITY.CANCELLED_AT, HALL.NAME, HALL.CITY, SEAT.ROW_NUMBER, SEAT.SEAT_NUMBER)
                .from(joined).where(condition).orderBy(ACTIVITY.DATE.asc(), ACTIVITY.START_TIME.asc(), TICKET.ID.asc())
                .limit(size).offset(page * size).fetch(row -> {
                    UUID ticketId = row.get(TICKET.ID);
                    Instant starts = LocalDateTime.of(row.get(ACTIVITY.DATE), row.get(ACTIVITY.START_TIME))
                            .atZone(ZoneId.of("Europe/Prague")).toInstant();
                    long maximum = Math.max(0, Math.min(86400, Duration.between(instant(snapshot), starts.minusSeconds(14400)).getSeconds()));
                    BigDecimal price = row.get(TICKET.PURCHASE_PRICE);
                    var unfinished = auctions.findUnfinishedByTicketId(ticketId).orElse(null);
                    String reason = restriction;
                    if (reason == null && (!"SOLD".equals(row.get(TICKET.STATUS)) || !"PAID".equals(row.get(APP_ORDER.STATUS)))) reason = "TICKET_NOT_ELIGIBLE";
                    if (reason == null && row.get(ACTIVITY.CANCELLED_AT) != null) reason = "EVENT_CANCELLED";
                    if (reason == null && maximum < 1) reason = "EVENT_TOO_CLOSE";
                    if (reason == null && price == null) reason = "ORIGINAL_PRICE_UNAVAILABLE";
                    if (reason == null && price.signum() <= 0) reason = "TICKET_NOT_ELIGIBLE";
                    if (reason == null && unfinished != null) reason = "TICKET_ON_AUCTION";
                    return new AuctionTicketResponse(ticketId, row.get(TICKET.ORDER_ID), row.get(ACTIVITY.ID), row.get(ACTIVITY.NAME),
                            starts, row.get(HALL.NAME), row.get(HALL.CITY), row.get(SEAT.ROW_NUMBER), row.get(SEAT.SEAT_NUMBER),
                            row.get(OFFER.TYPE), row.get(TICKET.STATUS), row.get(APP_ORDER.STATUS), price,
                            preview(price, "0.90"), preview(price, "0.01"), preview(price, "1.50"), preview(price, "1.75"),
                            preview(price, "1.50"), preview(price, "0.25"), reason == null, reason, maximum,
                            unfinished == null ? null : unfinished.getId(), instant(snapshot));
                });
        return new AuctionPage<>(items, total, page, size);
    }

    /** Each invocation commits one row; SKIP LOCKED permits several application instances. */
    public boolean finishNextDue() {
        var due = auctions.lockNextDue(now());
        if (due.isEmpty()) return false;
        settle(due.get(), now()); return true;
    }

    private void settle(Auction auction, LocalDateTime now) {
        if (auction.getStatus() == AuctionStatus.BUY_NOW_PENDING) {
            var reservation = ledger.reservation(auction.getId());
            if (reservation == null || !reservation.expires().isAfter(now)) {
                ledger.release(auction.getId()); auction.setStatus(AuctionStatus.ACTIVE); auctions.save(auction);
            }
        }
        AuctionStatus previous = auction.getStatus();
        projectStatus(auction, now);
        if (previous == AuctionStatus.ACTIVE && auction.getWinner() != null) notifyWinner(auction,now);
        if (previous != auction.getStatus()) {
            if (auction.getStatus() == AuctionStatus.PAYMENT_EXPIRED)
                ledger.expired(auction,now,unpaidWinThreshold,restrictionDays);
            if (previous == AuctionStatus.ACTIVE && auction.getStatus() == AuctionStatus.EXPIRED)
                ledger.notify(auction.getSeller().getId(),auction.getId(),"AUCTION_NO_BIDS","Your auction ended without bids. You may list the ticket again.",now);
            if (previous == AuctionStatus.ACTIVE) autoBids.deactivateAll(auction.getId(), now);
            auctions.save(auction);
        }
    }

    /** Read projections enforce the clock even if a background worker has not committed yet. */
    private void projectStatus(Auction auction, LocalDateTime now) {
        if (auction.getStatus() == AuctionStatus.BUY_NOW_PENDING) {
            var reservation = ledger.reservation(auction.getId());
            if (reservation == null || !reservation.expires().isAfter(now)) auction.setStatus(AuctionStatus.ACTIVE);
        }
        if (auction.getStatus() == AuctionStatus.ACTIVE && !auction.getEndsAt().isAfter(now)) {
            finish(auction, auction.getEndsAt());
        }
        if (auction.getStatus() == AuctionStatus.AWAITING_PAYMENT && auction.getPaymentDeadline() != null
                && !auction.getPaymentDeadline().isAfter(now)) {
            auction.setStatus(AuctionStatus.PAYMENT_EXPIRED);
        }
    }

    private void notifyWinner(Auction auction,LocalDateTime now) {
        ledger.notify(auction.getWinner().getId(),auction.getId(),"AUCTION_WON","You won this auction.",auction.getCompletedAt());
        if(auction.getPaymentDeadline().isAfter(now))
            ledger.notify(auction.getWinner().getId(),auction.getId(),"PAYMENT_REQUIRED","Complete your auction payment before the one-hour deadline.",now);
        for(UUID participant:participants(auction.getId())) if(!participant.equals(auction.getWinner().getId()))
            ledger.notify(participant,auction.getId(),"AUCTION_LOST","This auction ended. Another bidder won.",now);
    }
    private java.util.List<UUID> participants(UUID id) {
        return dsl.select(AUCTION_BID.USER_ID).from(AUCTION_BID).where(AUCTION_BID.AUCTION_ID.eq(id))
                .union(dsl.select(AUTO_BID.USER_ID).from(AUTO_BID).where(AUTO_BID.AUCTION_ID.eq(id))).fetch(0,UUID.class);
    }
    private void notifyAutoLimits(Auction auction,LocalDateTime now) {
        var settings=dsl.select(AUTO_BID.USER_ID,AUTO_BID.UPDATED_AT).from(AUTO_BID)
                .where(AUTO_BID.AUCTION_ID.eq(auction.getId())).and(AUTO_BID.STATUS.eq("ACTIVE"))
                .and(AUTO_BID.MAXIMUM_AMOUNT.lt(nextMinimum(auction))).fetch();
        for(var setting:settings) NotificationPublisher.auction(dsl,setting.get(AUTO_BID.USER_ID),auction.getId(),
                "auto-limit:"+auction.getId()+":"+setting.get(AUTO_BID.USER_ID)+":"+setting.get(AUTO_BID.UPDATED_AT),
                "AUTO_BID_LIMIT_REACHED","Automatic bidding limit reached","Your automatic bidding limit has been reached. Check the auction status and your bidding settings.",now);
    }
    private void notifyEndingSoon(Auction auction,LocalDateTime now) {
        if(auction.getStatus()!=AuctionStatus.ACTIVE || !auction.getEndsAt().isAfter(now)
                || auction.getEndsAt().isAfter(now.plusMinutes(endingMinutes))) return;
        for(UUID participant:participants(auction.getId()))
            ledger.notify(participant,auction.getId(),"AUCTION_ENDING_SOON","An auction you joined is ending soon.",now);
    }
    /** Lock and recheck the business state in the same transaction as the reminder. */
    public void remind(UUID id) {
        var row=dsl.select(AUCTION.ID).from(AUCTION).where(AUCTION.ID.eq(id)).forUpdate().skipLocked().fetchOne();
        if(row==null) return;
        Auction auction=required(id); LocalDateTime now=now();
        notifyEndingSoon(auction,now);
        if(auction.getStatus()==AuctionStatus.AWAITING_PAYMENT && auction.getWinner()!=null
                && auction.getPaymentDeadline().isAfter(now) && !auction.getPaymentDeadline().isAfter(now.plusMinutes(paymentReminderMinutes)))
            ledger.notify(auction.getWinner().getId(),id,"PAYMENT_EXPIRING_SOON","Your auction payment deadline is approaching. Complete your payment now.",now);
    }
    private void finish(Auction auction, LocalDateTime wonAt) {
        auction.setCompletedAt(wonAt);
        if (auction.getCurrentLeader() == null) auction.setStatus(AuctionStatus.EXPIRED);
        else {
            auction.setWinner(auction.getCurrentLeader()); auction.setStatus(AuctionStatus.AWAITING_PAYMENT);
            auction.setPaymentDeadline(wonAt.plusHours(1));

        }
    }

    private Auction lockForBidding(UUID actor, UUID id) {
        Auction auction = locked(id);
        // Always auction first, then all possible responders and the actor in the same UUID
        // order across auctions. Check the clock only after any concurrent moderation commits.
        var responders = dsl.select(AUTO_BID.USER_ID).from(AUTO_BID)
                .where(AUTO_BID.AUCTION_ID.eq(id)).and(AUTO_BID.STATUS.eq(AutoBidStatus.ACTIVE.name()))
                .and(AUTO_BID.MAXIMUM_AMOUNT.ge(nextMinimum(auction)));
        requireAllowed(actor, APP_USER.ID.in(responders));
        return auction;
    }

    private void requireAllowed(UUID actor) {
        requireAllowed(actor, DSL.falseCondition());
    }

    private void requireAllowed(UUID actor, Condition responders) {
        if (actor == null) throw unauthorized();
        var accounts = dsl.select(APP_USER.ID, APP_USER.ACCOUNT_STATUS, APP_USER.RESTRICTION_VERSION, APP_USER.RESTRICTION_SYNCED_VERSION)
                .from(APP_USER).where(APP_USER.ID.eq(actor).or(responders))
                .orderBy(APP_USER.ID.asc()).forNoKeyUpdate().fetchMap(APP_USER.ID);
        var user = accounts.get(actor);
        if (user == null) throw unauthorized();
        if ("BANNED".equals(user.get(APP_USER.ACCOUNT_STATUS))) throw new AccountBannedException();
        if (user.get(APP_USER.RESTRICTION_SYNCED_VERSION) < user.get(APP_USER.RESTRICTION_VERSION)) throw new RestrictionSyncPendingException();
        if (ledger.restriction(actor,now()) != null) throw new AuctionException(HttpStatus.FORBIDDEN,"AUCTION_RESTRICTED","Auction participation is temporarily restricted");
    }
    private cz.fit.cvut.seatlock.generated.tables.records.AuctionCommandRecord replay(UUID actor, UUID key, String operation, String fingerprint) {
        var record = dsl.selectFrom(AUCTION_COMMAND).where(AUCTION_COMMAND.USER_ID.eq(actor))
                .and(AUCTION_COMMAND.REQUEST_KEY.eq(key)).fetchOne();
        if (record != null && (!record.getOperation().equals(operation) || !record.getFingerprint().equals(fingerprint(fingerprint))))
            throw conflict("IDEMPOTENCY_CONFLICT", "Idempotency-Key was already used for a different request");
        return record;
    }
    private void remember(UUID actor, UUID key, String operation, String fingerprint, UUID id, UUID bid) {
        dsl.insertInto(AUCTION_COMMAND).set(AUCTION_COMMAND.USER_ID, actor).set(AUCTION_COMMAND.REQUEST_KEY, key)
                .set(AUCTION_COMMAND.OPERATION, operation).set(AUCTION_COMMAND.FINGERPRINT, fingerprint(fingerprint))
                .set(AUCTION_COMMAND.AUCTION_ID, id).set(AUCTION_COMMAND.BID_ID, bid).execute();
    }
    private Auction required(UUID id) { return auctions.findById(id).orElseThrow(AuctionService::missing); }
    private Auction locked(UUID id) { return auctions.lock(id).orElseThrow(AuctionService::missing); }
    private LocalDateTime now() { return dsl.select(DSL.field("timezone('UTC', clock_timestamp())", LocalDateTime.class)).fetchSingle(0, LocalDateTime.class); }
    private AuctionResponse response(Auction a, UUID viewer) {
        return response(a, viewer, now());
    }
    private AuctionResponse response(Auction a, UUID viewer, LocalDateTime snapshotTime) {
        projectStatus(a,snapshotTime);
        var event = dsl.select(ACTIVITY.ID, ACTIVITY.NAME, ACTIVITY.DESCRIPTION, ACTIVITY.DATE, ACTIVITY.START_TIME, HALL.NAME, HALL.CITY,
                        ACTIVITY_CATEGORY.NAME, SEAT.ROW_NUMBER, SEAT.SEAT_NUMBER).from(TICKET)
                .join(OFFER).on(TICKET.OFFER_ID.eq(OFFER.ID)).join(ACTIVITY).on(OFFER.ACTIVITY_ID.eq(ACTIVITY.ID))
                .join(SEAT).on(TICKET.SEAT_ID.eq(SEAT.ID)).join(HALL).on(ACTIVITY.HALL_ID.eq(HALL.ID))
                .join(ACTIVITY_CATEGORY).on(ACTIVITY.ACTIVITY_CATEGORY_ID.eq(ACTIVITY_CATEGORY.ID))
                .where(TICKET.ID.eq(a.getTicket().getId())).fetchSingle();
        boolean seller = Objects.equals(a.getSeller().getId(), viewer);
        boolean active = a.getStatus() == AuctionStatus.ACTIVE;
        boolean allowed = viewer != null && ledger.restriction(viewer,snapshotTime) == null && dsl.fetchExists(APP_USER, APP_USER.ID.eq(viewer)
                .and(APP_USER.ACCOUNT_STATUS.eq("ACTIVE")).and(APP_USER.RESTRICTION_SYNCED_VERSION.ge(APP_USER.RESTRICTION_VERSION)));
        BigDecimal next = nextMinimum(a);
        if (!active || a.getMaximumPrice() == null || next.compareTo(a.getMaximumPrice()) > 0) next = null;
        var reservation = ledger.reservation(a.getId());
        if (reservation != null && !reservation.expires().isAfter(snapshotTime)) reservation = null;
        var receipt = ledger.sale(a.getId());
        boolean reservedByMe = reservation != null && Objects.equals(viewer,reservation.buyer());
        boolean canPay = reservedByMe && a.getStatus() == AuctionStatus.BUY_NOW_PENDING
                || a.getStatus() == AuctionStatus.AWAITING_PAYMENT && a.getWinner() != null && Objects.equals(viewer,a.getWinner().getId());
        BigDecimal paymentAmount = !canPay ? null : reservedByMe ? a.getBuyNowPrice() : a.getCurrentPrice();
        BigDecimal sellerAmount = paymentAmount == null ? null : reservedByMe ? ratio(a.getOriginalPrice(),"1.50") : paymentAmount;
        boolean ownReceipt = receipt != null && (Objects.equals(viewer,receipt.buyer()) || seller);
        if (ownReceipt) { paymentAmount = receipt.amount(); sellerAmount = receipt.sellerAmount(); }
        return new AuctionResponse(a.getId(), a.getTicket().getId(), event.get(ACTIVITY.ID), event.get(ACTIVITY.NAME),
                LocalDateTime.of(event.get(ACTIVITY.DATE), event.get(ACTIVITY.START_TIME)).atZone(ZoneId.of("Europe/Prague")).toInstant(), a.getOriginalPrice(),
                a.getStartingPrice(), a.getCurrentPrice(), a.getMinimumIncrement(), a.getMaximumPrice(), a.getBuyNowPrice(),
                ratio(a.getOriginalPrice(), "1.50"), ratio(a.getOriginalPrice(), "0.25"), instant(a.getCreatedAt()), instant(a.getEndsAt()),
                instant(a.getCompletedAt()), instant(a.getPaymentDeadline()), a.getStatus(), a.getCurrentLeader() != null,
                seller, a.getCurrentLeader() != null && Objects.equals(a.getCurrentLeader().getId(), viewer),
                a.getWinner() != null && Objects.equals(a.getWinner().getId(), viewer), instant(snapshotTime),
                event.get(HALL.NAME), event.get(HALL.CITY), event.get(SEAT.ROW_NUMBER), event.get(SEAT.SEAT_NUMBER),
                next, allowed && !seller && next != null, allowed && seller && active && a.getCurrentLeader() == null,
                reservation == null ? null : instant(reservation.expires()), reservedByMe ? reservation.token() : null,
                reservedByMe, allowed && !seller && active, canPay, reservedByMe && a.getStatus() == AuctionStatus.BUY_NOW_PENDING,
                paymentAmount,sellerAmount,paymentAmount == null ? null : paymentAmount.subtract(sellerAmount),
                receipt != null && Objects.equals(viewer,receipt.buyer()) ? receipt.order() : null,
                receipt == null ? null : instant(receipt.paidAt()),instant(ledger.restriction(viewer,snapshotTime)),
                dsl.fetchCount(AUCTION_BID, AUCTION_BID.AUCTION_ID.eq(a.getId())),
                !seller && viewer != null && dsl.fetchExists(AUCTION, AUCTION.ID.eq(a.getId()).and(participation(viewer, snapshotTime))),
                event.get(ACTIVITY.DESCRIPTION), event.get(ACTIVITY_CATEGORY.NAME),
                a.getCurrentLeader() == null ? null : bidderLabels(a.getId()).get(a.getCurrentLeader().getId()));
    }
    private AuctionBidResponse bidResponse(cz.fit.cvut.seatlock.generated.tables.records.AuctionBidRecord bid, UUID viewer) {
        return bidResponse(bid, viewer, bidderLabels(bid.getAuctionId()));
    }
    private AuctionBidResponse bidResponse(cz.fit.cvut.seatlock.generated.tables.records.AuctionBidRecord bid, UUID viewer,
            java.util.Map<UUID, String> labels) {
        return new AuctionBidResponse(bid.getId(), bid.getAuctionId(), bid.getAmount(), instant(bid.getPlacedAt()),
                Objects.equals(bid.getUserId(), viewer), AuctionBidType.valueOf(bid.getType()), labels.get(bid.getUserId()));
    }
    /** Labels are assigned by first bid inside this auction, with no cross-auction identifier. */
    private java.util.Map<UUID, String> bidderLabels(UUID auction) {
        var participants = dsl.select(AUCTION_BID.USER_ID).from(AUCTION_BID).where(AUCTION_BID.AUCTION_ID.eq(auction))
                .groupBy(AUCTION_BID.USER_ID).orderBy(DSL.min(AUCTION_BID.AMOUNT).asc(), AUCTION_BID.USER_ID.asc())
                .fetch(AUCTION_BID.USER_ID);
        java.util.Map<UUID, String> labels = new java.util.HashMap<>();
        for (int i = 0; i < participants.size(); i++) labels.put(participants.get(i), "Bidder " + (i + 1));
        return labels;
    }
    private static Instant instant(LocalDateTime value) { return value == null ? null : value.toInstant(ZoneOffset.UTC); }
    private static String amountFingerprint(UUID id, UUID key, BigDecimal amount) {
        // Reject values outside PostgreSQL NUMERIC before expanding exponent notation.
        if (key == null || amount == null || amount.signum() <= 0
                || amount.scale() > 16383 || (long) amount.precision() - amount.scale() > 131072)
            throw invalid("A positive decimal amount and Idempotency-Key are required");
        return id + ":" + amount.stripTrailingZeros().toPlainString();
    }
    private static String fingerprint(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", impossible);
        }
    }
    private static BigDecimal ratio(BigDecimal price, String factor) { return price.multiply(new BigDecimal(factor)); }
    private static BigDecimal preview(BigDecimal price, String factor) { return price == null ? null : ratio(price, factor); }
    private static User user(UUID id) { User user = new User(); user.setId(id); return user; }
    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100 || page > Integer.MAX_VALUE / size) throw invalid("Invalid page or size (1..100)");
    }
    private static AuctionException unauthorized() { return new AuctionException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is required"); }
    private static AuctionException missing() { return new AuctionException(HttpStatus.NOT_FOUND, "AUCTION_NOT_FOUND", "Auction or ticket not found"); }
    private static AuctionException invalid(String message) { return new AuctionException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message); }
    private static AuctionException conflict(String code, String message) { return new AuctionException(HttpStatus.CONFLICT, code, message); }
}
