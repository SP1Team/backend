package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.enums.AuctionStatus;
import cz.fit.cvut.seatlock.dto.*;
import org.junit.jupiter.api.Test;
import cz.fit.cvut.seatlock.security.*;
import cz.fit.cvut.seatlock.controller.AuctionController;
import cz.fit.cvut.seatlock.controller.GlobalRestExceptionHandler;
import cz.fit.cvut.seatlock.repository.UserRepository;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.mock.web.MockServletContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.http.MediaType;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.jooq.impl.DSL;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;

/** Runs only against disposable PostgreSQL schemas provided by AuctionPostgresFixture. */
@EnabledIfEnvironmentVariable(named = "SEATLOCK_AUCTION_POSTGRES_TESTS", matches = "true")
class AuctionMarketplacePostgresTest extends AuctionPostgresFixture {
    AuctionPage<AuctionResponse> list(UUID actor, String scope) {
        return service.list(actor, scope, null, null, "", "endsAt", 0, 100, AuctionFilters.NONE);
    }
    AuctionResponse listing(String name, String city, String category, String price, int days, int duration) {
        UUID venue = UUID.randomUUID(), event = UUID.randomUUID(), zone = UUID.randomUUID(), seat = UUID.randomUUID(), id = UUID.randomUUID();
        UUID cat = dsl.select(ACTIVITY_CATEGORY.ID).from(ACTIVITY_CATEGORY).where(ACTIVITY_CATEGORY.NAME.eq(category)).fetchOne(ACTIVITY_CATEGORY.ID);
        if (cat == null) { cat = UUID.randomUUID(); dsl.insertInto(ACTIVITY_CATEGORY).set(ACTIVITY_CATEGORY.ID,cat).set(ACTIVITY_CATEGORY.NAME,category).execute(); }
        dsl.insertInto(HALL).set(HALL.ID,venue).set(HALL.NAME,"Venue " + venue).set(HALL.CITY,city).set(HALL.ADDRESS,"Street " + venue).execute();
        LocalDateTime start = dbNow().plusDays(days).atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Europe/Prague")).toLocalDateTime();
        dsl.insertInto(ACTIVITY).set(ACTIVITY.ID,event).set(ACTIVITY.NAME,name).set(ACTIVITY.DESCRIPTION,"Actual event description")
                .set(ACTIVITY.DATE,start.toLocalDate()).set(ACTIVITY.START_TIME,start.toLocalTime()).set(ACTIVITY.END_TIME,start.toLocalTime().plusHours(1))
                .set(ACTIVITY.HALL_ID,venue).set(ACTIVITY.ACTIVITY_CATEGORY_ID,cat).execute();
        dsl.insertInto(OFFER).set(OFFER.ID,zone).set(OFFER.ACTIVITY_ID,event).set(OFFER.TYPE,"STANDARD").set(OFFER.PRICE,new BigDecimal(price)).execute();
        dsl.insertInto(SEAT).set(SEAT.ID,seat).set(SEAT.HALL_ID,venue).set(SEAT.ROW_NUMBER,1).set(SEAT.SEAT_NUMBER,1).execute();
        dsl.insertInto(TICKET).set(TICKET.ID,id).set(TICKET.ORDER_ID,order).set(TICKET.SEAT_ID,seat).set(TICKET.OFFER_ID,zone).set(TICKET.STATUS,"SOLD")
                .set(TICKET.PURCHASE_PRICE,new BigDecimal(price)).execute();
        return service.create(seller,UUID.randomUUID(),new CreateAuctionRequest(id,(long)duration));
    }

    @Test void allFiltersApplyBeforePaginationAndCountUsesCurrentPriceAndInclusiveLocalEventDate() {
        var a = listing("Jazz Brno", "Brno", "Music", "500", 4, 600);
        var b = listing("JAZZ second", "Brno", "Music", "600", 4, 600);
        listing("Jazz wrong city", "Prague", "Music", "500", 4, 600);
        listing("Jazz wrong category", "Brno", "Theatre", "500", 4, 600);
        listing("Jazz wrong date", "Brno", "Music", "500", 6, 600);
        listing("Jazz too expensive", "Brno", "Music", "900", 4, 600);
        bid(buyer,a.id(),"560.00000000000000000001");
        LocalDate day = a.eventStartsAt().atZone(ZoneId.of("Europe/Prague")).toLocalDate();
        var filter = new AuctionFilters("bRNo","music",day,day,new BigDecimal("540"),new BigDecimal("560.00000000000000000001"));
        var first = service.list(null,"all",null,null," JaZz ","priceAsc",0,1,filter);
        var second = service.list(null,"all",null,null,"jazz","priceAsc",1,1,filter);
        assertThat(first.total()).isEqualTo(2); assertThat(second.total()).isEqualTo(2);
        assertThat(first.items()).extracting(AuctionResponse::id).containsExactly(b.id());
        assertThat(second.items()).extracting(AuctionResponse::id).containsExactly(a.id());
        assertThat(service.list(null,"all",null,null,"jazz","priceAsc",2,1,filter).items()).isEmpty();
        assertThat(service.filterOptions().cities()).containsExactly("Brno","Prague");
        assertThat(service.filterOptions().categories()).containsExactly("Music","Theatre");
    }

    @Test void sortOrdersAreStableAndEachPageHasExactCount() {
        var high = listing("Higher", "Prague", "Music", "700", 4, 900);
        var low = listing("Lower", "Prague", "Music", "300", 4, 600);
        var middle = listing("Middle", "Prague", "Music", "500", 4, 1200);
        var orders = Map.of("priceAsc",List.of(low.id(),middle.id(),high.id()),"priceDesc",List.of(high.id(),middle.id(),low.id()),
                "endsAt",List.of(low.id(),high.id(),middle.id()),"createdAt",List.of(middle.id(),low.id(),high.id()));
        for (var sort : orders.keySet()) for (int page = 0; page < 3; page++) {
            var result = service.list(null,"all",null,null,"",sort,page,1,AuctionFilters.NONE);
            assertThat(result.total()).isEqualTo(3); assertThat(result.items()).extracting(AuctionResponse::id).containsExactly(orders.get(sort).get(page));
        }
    }

    @Test void catalogCountAndItemsShareOneSnapshotDuringConcurrentListingCreation() {
        var original = create(600);
        var inserted = new java.util.concurrent.atomic.AtomicBoolean();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        var listener = new org.jooq.impl.DefaultExecuteListener() {
            @Override public void fetchEnd(org.jooq.ExecuteContext context) {
                if (context.sql() != null && context.sql().startsWith("select count(*) from \"auction\"")
                        && inserted.compareAndSet(false,true)) {
                    try { executor.submit(() -> listing("Concurrent", "Brno", "Music", "500", 4,600)).get(10,java.util.concurrent.TimeUnit.SECONDS); }
                    catch (Exception failure) { throw new AssertionError(failure); }
                }
            }
        };
        var observing = DSL.using(dsl.configuration().derive(listener));
        var reader = proxy(new AuctionService(observing,new cz.fit.cvut.seatlock.repository.AuctionRepository(observing),
                new cz.fit.cvut.seatlock.repository.AuctionBidRepository(observing),new cz.fit.cvut.seatlock.repository.AutoBidRepository(observing)),AuctionService.class);
        try {
            var snapshot = reader.list(null,"all",null,null,"","endsAt",0,20,AuctionFilters.NONE);
            assertThat(inserted).isTrue(); assertThat(snapshot.total()).isOne();
            assertThat(snapshot.items()).extracting(AuctionResponse::id).containsExactly(original.id());
            assertThat(list(null,"all").total()).isEqualTo(2);
        } finally { executor.shutdownNow(); }
    }

    @Test void defaultCatalogAndOptionsExcludeExpiredRowsWithoutWaitingForWorkerButIncludeLiveReservations() {
        var live = create(600); var reserved = service.reserveBuyNow(buyer,UUID.randomUUID(),live.id());
        var expired = listing("Other", "Berlin", "Old", "500", 4, 600); past(expired.id(),dbNow().minusSeconds(1));
        assertThat(list(null,"all").items()).extracting(AuctionResponse::id).containsExactly(live.id());
        assertThat(list(null,"all").items().getFirst().status()).isEqualTo(AuctionStatus.BUY_NOW_PENDING);
        assertThat(service.filterOptions().cities()).containsExactly("Prague");
        assertThat(service.filterOptions().categories()).containsExactly("Category");
        assertThat(list(buyer,"awaiting-payment").items()).extracting(AuctionResponse::id).containsExactly(live.id());
        assertThat(list(other,"awaiting-payment").total()).isZero();
        assertThat(list(buyer,"won").total()).isZero();
        assertThat(reserved.buyNowReservationId()).isNotNull();
    }

    @Test void unprocessedOrdinaryDeadlineAppearsInOnlyActualWinnersViewsAndPaymentExpiryRemovesObligation() {
        var a = create(600); bid(buyer,a.id(),"450"); past(a.id(),dbNow().minusSeconds(1));
        var awaiting = list(buyer,"awaiting-payment").items().getFirst();
        assertThat(awaiting.status()).isEqualTo(AuctionStatus.AWAITING_PAYMENT);
        assertThat(awaiting.paymentDeadline()).isEqualTo(awaiting.endsAt().plusSeconds(3600));
        assertThat(awaiting.canPay()).isTrue(); assertThat(awaiting.winner()).isTrue();
        assertThat(list(buyer,"won").total()).isOne(); assertThat(list(other,"won").total()).isZero();
        assertThat(list(seller,"awaiting-payment").total()).isZero(); assertThat(list(buyer,"history").total()).isZero();
        past(a.id(),dbNow().minusHours(2));
        assertThat(list(buyer,"awaiting-payment").total()).isZero();
        assertThat(list(buyer,"won").items().getFirst().status()).isEqualTo(AuctionStatus.PAYMENT_EXPIRED);
        assertThat(list(buyer,"history").total()).isOne(); assertThat(list(seller,"history").total()).isOne();
        assertThat(list(other,"history").total()).isZero(); assertThat(list(null,"all").total()).isZero();
    }

    @Test void buyNowSalesAndRepeatResalesRemainBoundToHistoricalSellerAndActualBuyer() {
        var first = create(600); var hold = service.reserveBuyNow(buyer,UUID.randomUUID(),first.id());
        service.pay(buyer,UUID.randomUUID(),first.id(),new AuctionPaymentRequest(hold.buyNowReservationId()));
        assertThat(list(seller,"sales-history").items()).extracting(AuctionResponse::id).containsExactly(first.id());
        assertThat(list(buyer,"won").items()).extracting(AuctionResponse::id).containsExactly(first.id());
        assertThat(list(buyer,"participating").total()).isOne(); assertThat(list(buyer,"history").total()).isOne();
        assertThat(list(buyer,"sales-history").total()).isZero(); assertThat(list(other,"history").total()).isZero();
        var resale = service.create(buyer,UUID.randomUUID(),new CreateAuctionRequest(ticket,600L));
        var next = service.reserveBuyNow(other,UUID.randomUUID(),resale.id());
        service.pay(other,UUID.randomUUID(),resale.id(),new AuctionPaymentRequest(next.buyNowReservationId()));
        assertThat(list(seller,"mine").items()).extracting(AuctionResponse::id).containsExactly(first.id());
        assertThat(list(buyer,"mine").items()).extracting(AuctionResponse::id).containsExactly(resale.id());
        assertThat(list(buyer,"sales-history").items()).extracting(AuctionResponse::id).containsExactly(resale.id());
        assertThat(list(other,"won").items()).extracting(AuctionResponse::id).containsExactly(resale.id());
        assertThat(list(buyer,"history").total()).isEqualTo(2);
        assertThat(list(seller,"history").total()).isOne();
        assertThat(list(other,"sales-history").total()).isZero();
        assertThat(service.get(first.id(),seller).sellerAmount()).isEqualByComparingTo("750");
    }

    @Test void automaticOnlyAndDisabledSettingsRemainInMyBidsButNotInStrangersHistory() {
        var a = create(600);
        service.setAutoBid(buyer,UUID.randomUUID(),a.id(),new SetAutoBidRequest(new BigDecimal("460")));
        service.disableAutoBid(buyer,UUID.randomUUID(),a.id());
        assertThat(list(buyer,"participating").total()).isOne();
        assertThat(service.get(a.id(),buyer).participating()).isTrue();
        assertThat(service.get(a.id(),other).participating()).isFalse();
        past(a.id(),dbNow().minusHours(2));
        assertThat(list(buyer,"history").total()).isOne(); assertThat(list(other,"history").total()).isZero();
    }

    @Test void leaderLabelsAndCountsRefreshForSpectatorsAndStayStableAcrossBidsWithoutExposingIdentities() {
        var a = create(600); var first = bid(buyer,a.id(),"450");
        var before = service.get(a.id(),null);
        assertThat(before.bidCount()).isOne(); assertThat(before.leaderLabel()).isEqualTo("Bidder 1");
        bid(other,a.id(),"455");
        assertThat(service.get(a.id(),null).leaderLabel()).isEqualTo("Bidder 2");
        bid(buyer,a.id(),"460");
        var after = service.get(a.id(),null);
        assertThat(after.bidCount()).isEqualTo(3); assertThat(after.leaderLabel()).isEqualTo(first.bidderLabel());
        assertThat(service.history(a.id(),null,0,20).items()).extracting(AuctionBidResponse::bidderLabel).containsExactly("Bidder 1","Bidder 2","Bidder 1");
        assertThat(service.history(a.id(),null,0,20).items()).allMatch(b -> !b.own());
        assertThat(service.get(a.id(),buyer).leading()).isTrue(); assertThat(service.get(a.id(),other).leading()).isFalse();
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        String json = mapper.writeValueAsString(after) + mapper.writeValueAsString(service.history(a.id(),null,0,20));
        assertThat(json).doesNotContain(buyer.toString(),other.toString(),seller.toString(),"userId","email","maximumAmount");
        var another = listing("Next", "Prague", "Music", "500", 4,600); bid(other,another.id(),"450");
        assertThat(service.get(another.id(),null).leaderLabel()).isEqualTo("Bidder 1");
    }

    @Test void reservationTokenAndReceiptArePrivateAcrossListDetailAndEveryPersonalScope() {
        var a = create(600); var reservation = service.reserveBuyNow(buyer,UUID.randomUUID(),a.id());
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        for (UUID actor : Arrays.asList(null,seller,other)) {
            String json = mapper.writeValueAsString(service.get(a.id(),actor)) + mapper.writeValueAsString(list(actor,"all"));
            assertThat(json).doesNotContain(reservation.buyNowReservationId().toString());
        }
        service.pay(buyer,UUID.randomUUID(),a.id(),new AuctionPaymentRequest(reservation.buyNowReservationId()));
        UUID buyerOrder = service.get(a.id(),buyer).buyerOrderId();
        for (UUID actor : Arrays.asList(null,seller,other)) assertThat(mapper.writeValueAsString(service.get(a.id(),actor))).doesNotContain(buyerOrder.toString());
        for (String scope : List.of("mine","participating","won","awaiting-payment","sales-history","history")) {
            assertCode(() -> list(null,scope),"UNAUTHORIZED");
            assertThat(list(other,scope).total()).isZero();
        }
    }

    @Test void expiredReservationIsNotAnObligationOrParticipationAndCancelledAuctionsAreInSellerHistory() {
        var a = create(600); service.reserveBuyNow(buyer,UUID.randomUUID(),a.id());
        dsl.execute("update auction_reservation set created_at=?,expires_at=? where auction_id=?",dbNow().minusMinutes(11),dbNow().minusSeconds(1),a.id());
        assertThat(list(buyer,"awaiting-payment").total()).isZero(); assertThat(list(buyer,"participating").total()).isZero();
        assertThat(list(null,"all").items().getFirst().status()).isEqualTo(AuctionStatus.ACTIVE);
        service.cancel(seller,UUID.randomUUID(),a.id());
        assertThat(list(seller,"history").items().getFirst().status()).isEqualTo(AuctionStatus.CANCELLED);
        assertThat(list(buyer,"history").total()).isZero(); assertThat(list(seller,"sales-history").total()).isZero();
    }

    @Configuration
    @EnableWebMvc
    @Import({SecurityConfig.class,
            JWTAuthenticationFilter.class, JWTUtils.class,
            AuctionController.class, GlobalRestExceptionHandler.class})
    static class HttpConfiguration {}

    @Test void actualHttpSecurityAndJsonUseDatabaseBackedPrincipalAndKeepCheckoutAndHistoriesPrivate() throws Exception {
        var a = create(600); bid(buyer,a.id(),"450");
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                    Map.of("security.jwt.secret","AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")));
            var users = new SeatlockUserDetailsService(new UserRepository(dsl));
            context.addBeanFactoryPostProcessor(factory -> {
                factory.registerSingleton("auctionService", service);
                factory.registerSingleton("auctionPaymentCommands", new AuctionPaymentCommands(service,dsl,manager));
                factory.registerSingleton("seatlockUserDetailsService", users);
            });
            context.register(HttpConfiguration.class); context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context)
                    .apply(springSecurity()).build();
            var jwt = context.getBean(JWTUtils.class);
            String ownerToken = "Bearer " + jwt.generateToken(users.loadUserByUsername(seller + "@example.invalid"));
            String buyerToken = "Bearer " + jwt.generateToken(users.loadUserByUsername(buyer + "@example.invalid"));
            String strangerToken = "Bearer " + jwt.generateToken(users.loadUserByUsername(other + "@example.invalid"));
            for (String scope : List.of("mine","participating","won","awaiting-payment","sales-history","history")) {
                mvc.perform(get("/api/auctions/"+scope))
                        .andExpect(status().isUnauthorized());
                mvc.perform(get("/api/auctions/"+scope)
                        .header("Authorization",strangerToken).param("userId",seller.toString()))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.total").value(0));
            }
            mvc.perform(get("/api/auctions")
                    .param("city","Prague").param("category","Category").param("q","event").param("minPrice","450").param("maxPrice","450"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[0].bidCount").value(1))
                    .andExpect(jsonPath("$.items[0].leaderLabel").value("Bidder 1"))
                    .andExpect(header().string("Cache-Control","private, no-store"));
            mvc.perform(get("/api/auctions")
                    .param("minPrice","999").param("maxPrice","1"))
                    .andExpect(status().isBadRequest());
            mvc.perform(get("/api/auctions/mine").header("Authorization",ownerToken))
                    .andExpect(jsonPath("$.items[0].seller").value(true));
            String reserve = mvc.perform(post("/api/auctions/{id}/buy-now",a.id())
                    .header("Authorization",buyerToken).header("Idempotency-Key",UUID.randomUUID()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
            String token = mapper.readTree(reserve).get("buyNowReservationId").asString();
            String publicJson = mvc.perform(get("/api/auctions/{id}",a.id()))
                    .andReturn().getResponse().getContentAsString();
            assertThat(publicJson).doesNotContain(token,buyer.toString(),seller.toString(),"maximumAmount");
            mvc.perform(post("/api/auctions/{id}/pay",a.id())
                    .header("Authorization",buyerToken).header("Idempotency-Key",UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"reservationId\":\""+token+"\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"));
            mvc.perform(get("/api/auctions/won").header("Authorization",buyerToken))
                    .andExpect(jsonPath("$.total").value(1));
            mvc.perform(get("/api/auctions/sales-history").header("Authorization",ownerToken))
                    .andExpect(jsonPath("$.total").value(1));
        }
    }

    @Test void invalidRangesUnknownSortScopeAndHugePaginationAreRejectedBeforeQueries() {
        var date = LocalDate.now();
        for (var filter : List.of(new AuctionFilters(null,null,date,date.minusDays(1),null,null),
                new AuctionFilters(null,null,null,null,new BigDecimal("10"),BigDecimal.ONE),
                new AuctionFilters(null,null,null,null,new BigDecimal("-1"),null),
                new AuctionFilters("x".repeat(256),null,null,null,null,null))) {
            assertCode(() -> service.list(null,"all",null,null,"","endsAt",0,20,filter),"INVALID_REQUEST");
        }
        assertCode(() -> service.list(null,"all",null,null,"","nope",0,20,AuctionFilters.NONE),"INVALID_REQUEST");
        assertCode(() -> service.list(buyer,"not-a-scope",null,null,"","endsAt",0,20,AuctionFilters.NONE),"INVALID_REQUEST");
        assertCode(() -> service.list(null,"all",null,null,"","endsAt",Integer.MAX_VALUE,100,AuctionFilters.NONE),"INVALID_REQUEST");
    }
}
