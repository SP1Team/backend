package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.AuctionException;
import cz.fit.cvut.seatlock.repository.*;
import liquibase.*;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.jooq.*;
import org.jooq.impl.DSL;
import org.jooq.conf.Settings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Uses only the expendable PostgreSQL on port 55439, never application configuration. */
abstract class AuctionPostgresFixture {
    private static final String URL = "jdbc:postgresql://127.0.0.1:55439/auction_models_test";
    private static final String USER = "auction_test", PASSWORD = "auction_test_only";
    String schema;
    DSLContext dsl;
    DriverManagerDataSource source;
    DataSourceTransactionManager manager;
    AuctionService service;
    final UUID seller = UUID.randomUUID(), buyer = UUID.randomUUID(), other = UUID.randomUUID();
    final UUID activity = UUID.randomUUID(), offer = UUID.randomUUID(), order = UUID.randomUUID(), ticket = UUID.randomUUID();
    UUID hall;

    @BeforeEach void setup() throws Exception {
        schema = "auction_backend_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(URL, USER, PASSWORD)) {
            connection.createStatement().execute("CREATE SCHEMA " + schema);
        }
        source = new DriverManagerDataSource(URL + "?currentSchema=" + schema, USER, PASSWORD);
        try (var connection = source.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            database.setDefaultSchemaName(schema);
            try (var migration = new Liquibase("db/changelog/changelog-master.xml", new ClassLoaderResourceAccessor(), database)) {
                migration.update(new Contexts(), new LabelExpression());
            }
        }
        dsl = DSL.using(new TransactionAwareDataSourceProxy(source), SQLDialect.POSTGRES, new Settings().withRenderSchema(false).withExecuteLogging(false));
        manager = new DataSourceTransactionManager(source);
        service = service();
        fixture();
    }
    @AfterEach void cleanup() throws Exception {
        if (schema != null) try (var connection = DriverManager.getConnection(URL, USER, PASSWORD)) {
            connection.createStatement().execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
    AuctionService service() {
        return proxy(new AuctionService(dsl, new AuctionRepository(dsl), new AuctionBidRepository(dsl), new AutoBidRepository(dsl)), AuctionService.class);
    }
    <T> T proxy(T target, Class<T> type) {
        ProxyFactory factory = new ProxyFactory(target); factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return type.cast(factory.getProxy());
    }

    AuctionResponse create(long duration) { return service.create(seller, UUID.randomUUID(), new CreateAuctionRequest(ticket, duration)); }
    AuctionBidResponse bid(UUID actor, UUID id, String amount) { return service.bid(actor, UUID.randomUUID(), id, new PlaceAuctionBidRequest(new BigDecimal(amount))); }
    static void assertCode(Supplier<?> work, String code) { assertThatThrownBy(work::get).isInstanceOfSatisfying(AuctionException.class, e -> assertThat(e.getCode()).isEqualTo(code)); }
    static Object capture(Supplier<?> work) { try { return work.get(); } catch (RuntimeException ex) { return ex; } }
    @SafeVarargs static List<Object> race(Supplier<?>... operations) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(operations.length); CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (var operation : operations) futures.add(executor.submit(() -> { start.await(); return capture(operation); }));
            start.countDown(); List<Object> result = new ArrayList<>();
            for (var future : futures) result.add(future.get(15, TimeUnit.SECONDS)); return result;
        } finally { executor.shutdownNow(); }
    }
    LocalDateTime dbNow() { return dsl.select(DSL.field("timezone('UTC', clock_timestamp())", LocalDateTime.class)).fetchSingle(0, LocalDateTime.class); }
    void eventTime(LocalDateTime local) { dsl.update(ACTIVITY).set(ACTIVITY.DATE, local.toLocalDate()).set(ACTIVITY.START_TIME, local.toLocalTime()).where(ACTIVITY.ID.eq(activity)).execute(); }
    void past(UUID auction, LocalDateTime end) { dsl.update(AUCTION).set(AUCTION.CREATED_AT, end.minusHours(1)).set(AUCTION.ENDS_AT, end).where(AUCTION.ID.eq(auction)).execute(); }
    UUID newTicket(BigDecimal price) {
        UUID id = UUID.randomUUID(), seat = UUID.randomUUID();
        dsl.insertInto(SEAT).set(SEAT.ID, seat).set(SEAT.HALL_ID, hall).set(SEAT.ROW_NUMBER, 2).set(SEAT.SEAT_NUMBER, Math.abs(id.hashCode() % 10000)).execute();
        dsl.insertInto(TICKET).set(TICKET.ID, id).set(TICKET.ORDER_ID, order).set(TICKET.SEAT_ID, seat).set(TICKET.OFFER_ID, offer).set(TICKET.STATUS, "SOLD").set(TICKET.PURCHASE_PRICE, price).execute();
        return id;
    }
    private void fixture() {
        for (UUID id : List.of(seller, buyer, other)) dsl.insertInto(APP_USER).set(APP_USER.ID, id).set(APP_USER.EMAIL, id + "@example.invalid")
                .set(APP_USER.PASSWORD, "unused").set(APP_USER.NAME, "Test").set(APP_USER.SURNAME, "User").set(APP_USER.ROLE, "ROLE_CUSTOMER").execute();
        UUID category = UUID.randomUUID(); hall = UUID.randomUUID();
        dsl.insertInto(ACTIVITY_CATEGORY).set(ACTIVITY_CATEGORY.ID, category).set(ACTIVITY_CATEGORY.NAME, "Category").execute();
        dsl.insertInto(HALL).set(HALL.ID, hall).set(HALL.NAME, "Hall").set(HALL.ADDRESS, "Street").set(HALL.CITY, "Prague").execute();
        LocalDateTime event = dbNow().plusDays(3).atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Europe/Prague")).toLocalDateTime();
        dsl.insertInto(ACTIVITY).set(ACTIVITY.ID, activity).set(ACTIVITY.NAME, "Test EVENT").set(ACTIVITY.DATE, event.toLocalDate())
                .set(ACTIVITY.START_TIME, event.toLocalTime()).set(ACTIVITY.END_TIME, event.toLocalTime().plusHours(1)).set(ACTIVITY.HALL_ID, hall).set(ACTIVITY.ACTIVITY_CATEGORY_ID, category).execute();
        dsl.insertInto(OFFER).set(OFFER.ID, offer).set(OFFER.ACTIVITY_ID, activity).set(OFFER.TYPE, "STANDARD").set(OFFER.PRICE, new BigDecimal("500")).execute();
        dsl.insertInto(APP_ORDER).set(APP_ORDER.ID, order).set(APP_ORDER.USER_ID, seller).set(APP_ORDER.STATUS, "PAID").set(APP_ORDER.CREATED_AT, dbNow()).set(APP_ORDER.TOTAL_PRICE, new BigDecimal("500")).execute();
        UUID seat = UUID.randomUUID(); dsl.insertInto(SEAT).set(SEAT.ID, seat).set(SEAT.HALL_ID, hall).set(SEAT.ROW_NUMBER, 1).set(SEAT.SEAT_NUMBER, 1).execute();
        dsl.insertInto(TICKET).set(TICKET.ID, ticket).set(TICKET.ORDER_ID, order).set(TICKET.SEAT_ID, seat).set(TICKET.OFFER_ID, offer).set(TICKET.STATUS, "SOLD").set(TICKET.PURCHASE_PRICE, new BigDecimal("500")).execute();
    }
}
