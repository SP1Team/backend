package cz.fit.cvut.seatlock.repository;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cz.fit.cvut.seatlock.domain.*;
import cz.fit.cvut.seatlock.domain.enums.*;
import cz.fit.cvut.seatlock.service.OrderService;
import cz.fit.cvut.seatlock.service.AdminUserService;
import cz.fit.cvut.seatlock.exception.AdminUserException;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.conf.Settings;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.*;

import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;

/** Real PostgreSQL constraints/triggers/locks. Never reads the application datasource or .env. */
@EnabledIfEnvironmentVariable(named = "SEATLOCK_AUCTION_POSTGRES_TESTS", matches = "true")
class AuctionModelsPostgresTest {
    private static final String URL = "jdbc:postgresql://127.0.0.1:55439/auction_models_test";
    private static final String USER = "auction_test";
    private static final String PASSWORD = "auction_test_only";
    private String schema;
    private DriverManagerDataSource source;
    private DSLContext dsl;
    private TransactionTemplate transactions;
    private AuctionRepository auctions;
    private AuctionBidRepository bids;
    private AutoBidRepository autoBids;
    private final UUID seller = UUID.randomUUID();
    private final UUID buyer = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final UUID ticket = UUID.randomUUID();
    private final UUID activity = UUID.randomUUID();
    private final UUID seat = UUID.randomUUID();
    private final UUID otherSeat = UUID.randomUUID();
    private final UUID offer = UUID.randomUUID();
    private final LocalDateTime now = LocalDateTime.of(2026, 12, 12, 12, 0);

    @BeforeEach void setUp() throws Exception {
        schema = "auction_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(URL, USER, PASSWORD)) {
            connection.createStatement().execute("CREATE SCHEMA " + schema);
        }
        source = new DriverManagerDataSource(URL + "?currentSchema=" + schema, USER, PASSWORD);
        migrate();
        dsl = DSL.using(new TransactionAwareDataSourceProxy(source), SQLDialect.POSTGRES,
                new Settings().withRenderSchema(false));
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        auctions = new AuctionRepository(dsl);
        bids = new AuctionBidRepository(dsl);
        autoBids = new AutoBidRepository(dsl);
        fixture();
    }

    @AfterEach void cleanUp() throws Exception {
        if (schema != null) try (var connection = DriverManager.getConnection(URL, USER, PASSWORD)) {
            connection.createStatement().execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private Liquibase migration(java.sql.Connection connection) throws Exception {
        var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
        database.setDefaultSchemaName(schema);
        return new Liquibase("db/changelog/changelog-master.xml", new ClassLoaderResourceAccessor(), database);
    }

    private void migrate() throws Exception {
        try (var connection = source.getConnection(); var migration = migration(connection)) {
            migration.update(new Contexts(), new LabelExpression());
        }
    }

    @Test void upgradesExistingPaidTicketsAndCanRollbackAndReapplyWithoutChangingLegacyData() throws Exception {
        try (var connection = source.getConnection(); var migration = migration(connection)) {
            migration.rollback(6, new Contexts(), new LabelExpression());
        }
        assertThat(dsl.fetchExists(TICKET, TICKET.ID.eq(ticket))).isTrue();
        assertThat(new OrderRepository(dsl).findById(order).orElseThrow().getUser().getId()).isEqualTo(seller);
        migrate();
        migrate(); // An already applied changelog is a no-op, not a second set of tables/triggers.
        assertThat(auctions.save(auction()).getId()).isNotNull();
        assertThat(dsl.fetchCount(TICKET)).isOne();
        assertThat(dsl.fetchCount(APP_ORDER)).isOne();
    }

    @Test void generatedMetadataAndAllAuctionFieldsRoundTripWithExactMoney() {
        Auction auction = auction();
        auction.setOriginalPrice(new BigDecimal("100.1234567890123456789012345"));
        auction.setCurrentPrice(new BigDecimal("0.10").add(new BigDecimal("0.20")));
        auction.setMaximumPrice(new BigDecimal("999999999999999999999999.99999"));
        auction.setBuyNowPrice(new BigDecimal("150.45"));
        auction.setCurrentLeader(user(buyer));
        auction.setWinner(user(buyer));
        auction.setPaymentDeadline(now.plusDays(2));
        auction.setCompletedAt(now.plusHours(1));
        Auction saved = auctions.save(auction);
        Auction found = auctions.findById(saved.getId()).orElseThrow();
        assertThat(found).usingRecursiveComparison().isEqualTo(saved);
        assertThat(found.getOriginalPrice()).isEqualByComparingTo("100.1234567890123456789012345");
        assertThat(found.getCurrentPrice()).isEqualByComparingTo("0.30");
        assertThat(found.getMaximumPrice()).isEqualByComparingTo("999999999999999999999999.99999");
        assertThat(auctions.findUnfinishedByTicketId(ticket)).contains(saved);
        for (var table : java.util.List.of(AUCTION, AUCTION_BID, AUTO_BID)) {
            var actual = dsl.meta().getTables(table.getName()).stream()
                    .filter(t -> t.getSchema().getName().equals(schema)).findFirst().orElseThrow();
            assertThat(Arrays.stream(actual.fields()).map(org.jooq.Field::getName).toList())
                    .containsExactlyElementsOf(Arrays.stream(table.fields()).map(org.jooq.Field::getName).toList());
            for (var field : table.fields()) assertThat(actual.field(field.getName()).getDataType().getSQLType())
                    .isEqualTo(field.getDataType().getSQLType());
        }
    }

    @ParameterizedTest @EnumSource(AuctionStatus.class)
    void onlyUnfinishedStatusesLockTheTicketAndPreventAnotherAuction(AuctionStatus status) {
        Auction existing = auction();
        existing.setStatus(status);
        existing = auctions.save(existing);
        if (status.locksTicket()) {
            assertThatThrownBy(() -> auctions.save(auction())).isInstanceOf(DataAccessException.class);
            assertThatThrownBy(() -> dsl.update(TICKET).set(TICKET.STATUS, "USED").where(TICKET.ID.eq(ticket)).execute())
                    .isInstanceOf(DataAccessException.class).hasMessageContaining("locked");
            assertThat(auctions.findUnfinishedByTicketId(ticket)).contains(existing);
        } else {
            assertThat(auctions.findUnfinishedByTicketId(ticket)).isEmpty();
            assertThat(dsl.update(TICKET).set(TICKET.STATUS, "USED").where(TICKET.ID.eq(ticket)).execute()).isOne();
            dsl.update(TICKET).set(TICKET.STATUS, "SOLD").where(TICKET.ID.eq(ticket)).execute();
            assertThat(auctions.save(auction()).getId()).isNotEqualTo(existing.getId());
        }
    }

    @Test void locksAllExistingTicketAndOrderMutationPathsWithoutMovingOwnershipToTheWinner() {
        Auction saved = auctions.save(auction());
        saved.setStatus(AuctionStatus.AWAITING_PAYMENT);
        saved.setWinner(user(buyer));
        saved.setPaymentDeadline(now.plusDays(2));
        auctions.save(saved);
        assertThat(new OrderRepository(dsl).findById(order).orElseThrow().getUser().getId()).isEqualTo(seller);
        assertThatThrownBy(() -> dsl.update(APP_ORDER).set(APP_ORDER.USER_ID, buyer).where(APP_ORDER.ID.eq(order)).execute())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("locked");
        assertThatThrownBy(() -> dsl.update(APP_ORDER).set(APP_ORDER.STATUS, "CANCELLED").where(APP_ORDER.ID.eq(order)).execute())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("locked");
        UUID replacementOrder = paidOrder(buyer);
        assertThatThrownBy(() -> dsl.update(TICKET).set(TICKET.ORDER_ID, replacementOrder).where(TICKET.ID.eq(ticket)).execute())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("locked");
        assertThatThrownBy(() -> dsl.update(TICKET).set(TICKET.SEAT_ID, otherSeat).where(TICKET.ID.eq(ticket)).execute())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("locked");
        assertThatThrownBy(() -> new TicketRepository(dsl).delete(ticketRef(ticket)))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("locked");
        assertThatThrownBy(() -> new OrderRepository(dsl).delete(new OrderRepository(dsl).findById(order).orElseThrow()))
                .isInstanceOf(DataAccessException.class);
        // Existing repository saves of unchanged values remain compatible.
        assertThat(dsl.update(TICKET).set(TICKET.STATUS, "SOLD").where(TICKET.ID.eq(ticket)).execute()).isOne();
        assertThat(dsl.update(APP_ORDER).set(APP_ORDER.STATUS, "PAID").where(APP_ORDER.ID.eq(order)).execute()).isOne();
    }

    @Test void requiresTheActualOwnerAndPaidSoldTicketAndKeepsAuctionAssociationsImmutable() {
        Auction invalid = auction();
        invalid.setSeller(user(buyer));
        assertThatThrownBy(() -> auctions.save(invalid)).isInstanceOf(DataAccessException.class);
        dsl.update(TICKET).set(TICKET.STATUS, "AVAILABLE").where(TICKET.ID.eq(ticket)).execute();
        assertThatThrownBy(() -> auctions.save(auction())).isInstanceOf(DataAccessException.class);
        dsl.update(TICKET).set(TICKET.STATUS, "SOLD").where(TICKET.ID.eq(ticket)).execute();
        dsl.update(APP_ORDER).set(APP_ORDER.STATUS, "PENDING").where(APP_ORDER.ID.eq(order)).execute();
        assertThatThrownBy(() -> auctions.save(auction())).isInstanceOf(DataAccessException.class);
        dsl.update(APP_ORDER).set(APP_ORDER.STATUS, "PAID").where(APP_ORDER.ID.eq(order)).execute();
        Auction saved = auctions.save(auction());
        assertThatThrownBy(() -> dsl.update(AUCTION).set(AUCTION.TICKET_ID, UUID.randomUUID()).where(AUCTION.ID.eq(saved.getId())).execute())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("immutable");
        assertThatThrownBy(() -> dsl.update(AUCTION).set(AUCTION.SELLER_ID, buyer).where(AUCTION.ID.eq(saved.getId())).execute())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("immutable");
    }

    @Test void bidHistoryIsAppendOnlyAndSurvivesEveryTerminalStatus() {
        Auction saved = auctions.save(auction());
        AuctionBid first = bid(saved, AuctionBidType.MANUAL, "1.20", now.plusMinutes(1));
        AuctionBid second = bid(saved, AuctionBidType.AUTOMATIC, "1.30", now.plusMinutes(2));
        for (AuctionStatus status : AuctionStatus.values()) if (!status.locksTicket()) {
            saved.setStatus(status);
            saved.setCompletedAt(now.plusHours(1));
            auctions.save(saved);
            assertThat(bids.findByAuctionId(saved.getId())).extracting(AuctionBid::getId).containsExactly(first.getId(), second.getId());
        }
        assertThatThrownBy(() -> dsl.deleteFrom(AUCTION_BID).where(AUCTION_BID.ID.eq(first.getId())).execute())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> dsl.update(AUCTION_BID).set(AUCTION_BID.AMOUNT, BigDecimal.TEN).where(AUCTION_BID.ID.eq(first.getId())).execute())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> dsl.deleteFrom(AUCTION).where(AUCTION.ID.eq(saved.getId())).execute())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("history");
        assertThatThrownBy(() -> dsl.deleteFrom(TICKET).where(TICKET.ID.eq(ticket)).execute()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> dsl.deleteFrom(APP_USER).where(APP_USER.ID.eq(buyer)).execute()).isInstanceOf(DataAccessException.class);
    }

    @Test void rejectsInvalidAmountsStatusesDatesAndForeignKeysInTheDatabase() {
        Auction invalid = auction();
        invalid.setMinimumIncrement(BigDecimal.ZERO);
        assertThatThrownBy(() -> auctions.save(invalid)).isInstanceOf(DataAccessException.class);
        invalid.setMinimumIncrement(new BigDecimal("0.01"));
        invalid.setCurrentPrice(new BigDecimal("-1"));
        assertThatThrownBy(() -> auctions.save(invalid)).isInstanceOf(DataAccessException.class);
        invalid.setCurrentPrice(new BigDecimal("0.30"));
        invalid.setMaximumPrice(new BigDecimal("0.20"));
        assertThatThrownBy(() -> auctions.save(invalid)).isInstanceOf(DataAccessException.class);
        invalid.setMaximumPrice(null);
        invalid.setEndsAt(now);
        assertThatThrownBy(() -> auctions.save(invalid)).isInstanceOf(DataAccessException.class);
        Auction saved = auctions.save(auction());
        assertThatThrownBy(() -> dsl.update(AUCTION).set(AUCTION.STATUS, "UNKNOWN").where(AUCTION.ID.eq(saved.getId())).execute())
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> dsl.execute("UPDATE auction SET current_price = 'NaN'::numeric WHERE id = ?", saved.getId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> dsl.execute("UPDATE auction SET maximum_price = 'Infinity'::numeric WHERE id = ?", saved.getId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> bid(saved, AuctionBidType.MANUAL, "0", now)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> dsl.insertInto(AUCTION_BID).set(AUCTION_BID.ID, UUID.randomUUID())
                .set(AUCTION_BID.AUCTION_ID, UUID.randomUUID()).set(AUCTION_BID.USER_ID, buyer)
                .set(AUCTION_BID.AMOUNT, BigDecimal.ONE).set(AUCTION_BID.TYPE, "MANUAL").set(AUCTION_BID.PLACED_AT, now).execute())
                .isInstanceOf(DataAccessException.class);
    }

    @Test void existingAdminDeletionReturnsItsConflictAndPreservesBidderHistory() {
        Auction auction = auctions.save(auction());
        bid(auction, AuctionBidType.MANUAL, "1.20", now.plusMinutes(1));
        var users = new AdminUserService(new AdminUserRepository(dsl), null);
        assertThatThrownBy(() -> transactions.execute(status -> {
            users.delete(UUID.randomUUID(), buyer); return null;
        })).isInstanceOfSatisfying(AdminUserException.class,
                exception -> assertThat(exception.getCode()).isEqualTo("USER_DELETE_CONFLICT"));
        assertThat(dsl.fetchExists(APP_USER, APP_USER.ID.eq(buyer))).isTrue();
        assertThat(bids.findByAuctionId(auction.getId())).hasSize(1);
    }

    @Test void autoBidMaximumStaysPrivateInSerializationAndDebugSqlLogs() {
        Auction auction = auctions.save(auction());
        AutoBid setting = new AutoBid();
        setting.setAuction(auction);
        setting.setUser(user(buyer));
        setting.setMaximumAmount(new BigDecimal("987654321.1234567"));
        setting.setStatus(AutoBidStatus.ACTIVE);
        setting.setCreatedAt(now);
        setting.setUpdatedAt(now);
        Logger logger = (Logger) LoggerFactory.getLogger("org.jooq.tools.LoggerListener");
        Level previous = logger.getLevel();
        ListAppender<ILoggingEvent> output = new ListAppender<>();
        output.start();
        logger.addAppender(output);
        logger.setLevel(Level.DEBUG);
        AutoBid saved;
        try {
            saved = autoBids.save(setting);
            assertThat(autoBids.findByAuctionAndUserId(auction.getId(), buyer).orElseThrow().getMaximumAmount())
                    .isEqualByComparingTo(setting.getMaximumAmount());
            assertThat(autoBids.findByAuctionAndUserId(auction.getId(), seller)).isEmpty();
            assertThat(output.list).isEmpty();
        } finally {
            logger.detachAppender(output);
            logger.setLevel(previous);
        }
        String json = JsonMapper.builder().build().writeValueAsString(saved);
        assertThat(json).doesNotContain("maximumAmount", "987654321", "maximum_amount");
        assertThat(saved.toString()).doesNotContain("987654321");
        setting.setMaximumAmount(BigDecimal.ONE);
        assertThatThrownBy(() -> autoBids.save(setting)).isInstanceOf(DataAccessException.class); // one setting per user/auction
        saved.setStatus(AutoBidStatus.INACTIVE);
        saved.setUpdatedAt(now.plusHours(1));
        assertThat(autoBids.save(saved).getStatus()).isEqualTo(AutoBidStatus.INACTIVE);
        saved.setMaximumAmount(BigDecimal.ZERO);
        assertThatThrownBy(() -> autoBids.save(saved)).isInstanceOf(DataAccessException.class);
    }

    @Test void concurrentAuctionCreationSerializesAndOnlyOneCanCommit() throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Auction> first = executor.submit(() -> transactions.execute(status -> {
                Auction saved = auctions.save(auction());
                locked.countDown(); await(release); return saved;
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Auction> second = executor.submit(() -> auctions.save(auction()));
            assertThatThrownBy(() -> second.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isNotNull();
            assertThatThrownBy(() -> second.get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(DataAccessException.class);
            assertThat(dsl.fetchCount(AUCTION)).isOne();
        } finally { release.countDown(); }
    }

    @Test void ownerChangeWaitsForAuctionCreationThenFailsWithoutChangingTheSeller() throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Auction> first = executor.submit(() -> transactions.execute(status -> {
                Auction saved = auctions.save(auction()); locked.countDown(); await(release); return saved;
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Integer> second = executor.submit(() -> dsl.update(APP_ORDER).set(APP_ORDER.USER_ID, buyer).where(APP_ORDER.ID.eq(order)).execute());
            assertThatThrownBy(() -> second.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); first.get(5, TimeUnit.SECONDS);
            assertThatThrownBy(() -> second.get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(DataAccessException.class);
            assertThat(new OrderRepository(dsl).findById(order).orElseThrow().getUser().getId()).isEqualTo(seller);
        } finally { release.countDown(); }
    }

    @Test void auctionCreationWaitsForOwnerChangeThenRejectsTheStaleSeller() throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> first = executor.submit(() -> transactions.execute(status -> {
                int updated = dsl.update(APP_ORDER).set(APP_ORDER.USER_ID, buyer).where(APP_ORDER.ID.eq(order)).execute();
                locked.countDown(); await(release); return updated;
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Auction> second = executor.submit(() -> auctions.save(auction()));
            assertThatThrownBy(() -> second.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); first.get(5, TimeUnit.SECONDS);
            assertThatThrownBy(() -> second.get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(DataAccessException.class);
            assertThat(dsl.fetchCount(AUCTION)).isZero();
            assertThat(new OrderRepository(dsl).findById(order).orElseThrow().getUser().getId()).isEqualTo(buyer);
        } finally { release.countDown(); }
    }

    @ParameterizedTest @ValueSource(strings = {"transfer", "use", "delete"})
    void auctionCreationWaitsForTicketMutationAndChecksTheCommittedTicket(String operation) throws Exception {
        UUID newOrder = paidOrder(buyer);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> first = executor.submit(() -> transactions.execute(status -> {
                int updated = mutateTicket(operation, newOrder);
                locked.countDown(); await(release); return updated;
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Auction> second = executor.submit(() -> auctions.save(auction()));
            assertThatThrownBy(() -> second.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); first.get(5, TimeUnit.SECONDS);
            assertThatThrownBy(() -> second.get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(DataAccessException.class);
            assertThat(dsl.fetchCount(AUCTION)).isZero();
        } finally { release.countDown(); }
    }

    @ParameterizedTest @ValueSource(strings = {"transfer", "use", "delete"})
    void ticketMutationWaitsForAuctionCreationThenFails(String operation) throws Exception {
        UUID newOrder = paidOrder(buyer);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Auction> first = executor.submit(() -> transactions.execute(status -> {
                Auction saved = auctions.save(auction()); locked.countDown(); await(release); return saved;
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Integer> second = executor.submit(() -> mutateTicket(operation, newOrder));
            assertThatThrownBy(() -> second.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); first.get(5, TimeUnit.SECONDS);
            assertThatThrownBy(() -> second.get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(DataAccessException.class);
            assertThat(dsl.selectFrom(TICKET).where(TICKET.ID.eq(ticket)).fetchOne().getOrderId()).isEqualTo(order);
            assertThat(dsl.selectFrom(TICKET).where(TICKET.ID.eq(ticket)).fetchOne().getStatus()).isEqualTo("SOLD");
        } finally { release.countDown(); }
    }

    @ParameterizedTest @ValueSource(strings = {"transfer", "use", "owner", "order-status"})
    void repeatableReadSnapshotCannotBypassAnAuctionCreatedAfterTheSnapshot(String operation) throws Exception {
        UUID newOrder = paidOrder(buyer);
        var repeatableRead = new TransactionTemplate(new DataSourceTransactionManager(source));
        repeatableRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var snapshot = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> mutation = executor.submit(() -> repeatableRead.execute(status -> {
                dsl.fetchCount(APP_USER); // Establish a snapshot before the auction exists.
                snapshot.countDown(); await(release);
                return switch (operation) {
                    case "owner" -> dsl.update(APP_ORDER).set(APP_ORDER.USER_ID, buyer).where(APP_ORDER.ID.eq(order)).execute();
                    case "order-status" -> dsl.update(APP_ORDER).set(APP_ORDER.STATUS, "CANCELLED").where(APP_ORDER.ID.eq(order)).execute();
                    default -> mutateTicket(operation, newOrder);
                };
            }));
            assertThat(snapshot.await(5, TimeUnit.SECONDS)).isTrue();
            auctions.save(auction());
            release.countDown();
            assertThatThrownBy(() -> mutation.get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(DataAccessException.class);
            assertThat(dsl.selectFrom(TICKET).where(TICKET.ID.eq(ticket)).fetchOne().getOrderId()).isEqualTo(order);
            assertThat(new OrderRepository(dsl).findById(order).orElseThrow().getUser().getId()).isEqualTo(seller);
        } finally { release.countDown(); }
    }

    @Test void firstLockPreservesEveryExistingValueAndDifferentTicketsInOneOrderCanBeAuctionedConcurrently() throws Exception {
        UUID secondTicket = UUID.randomUUID();
        dsl.insertInto(TICKET).set(TICKET.ID, secondTicket).set(TICKET.ORDER_ID, order)
                .set(TICKET.SEAT_ID, otherSeat).set(TICKET.OFFER_ID, offer).set(TICKET.STATUS, "SOLD").execute();
        var oldOrder = dsl.selectFrom(APP_ORDER).where(APP_ORDER.ID.eq(order)).fetchOne().intoMap();
        var oldTicket = dsl.selectFrom(TICKET).where(TICKET.ID.eq(ticket)).fetchOne().intoMap();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Auction> first = executor.submit(() -> { await(start); return auctions.save(auction()); });
            Future<Auction> second = executor.submit(() -> {
                await(start); Auction candidate = auction(); candidate.setTicket(ticketRef(secondTicket));
                return auctions.save(candidate);
            });
            start.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isNotNull();
            assertThat(second.get(5, TimeUnit.SECONDS)).isNotNull();
        }
        assertThat(dsl.fetchCount(AUCTION)).isEqualTo(2);
        assertThat(dsl.selectFrom(APP_ORDER).where(APP_ORDER.ID.eq(order)).fetchOne().intoMap()).isEqualTo(oldOrder);
        assertThat(dsl.selectFrom(TICKET).where(TICKET.ID.eq(ticket)).fetchOne().intoMap()).isEqualTo(oldTicket);
    }

    @Test void rolledBackCreationDoesNotLeaveATicketLockedOrAnAuctionBehind() {
        assertThatThrownBy(() -> transactions.execute(status -> {
            auctions.save(auction()); throw new IllegalStateException("rollback fixture");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(dsl.fetchCount(AUCTION)).isZero();
        assertThat(dsl.update(APP_ORDER).set(APP_ORDER.USER_ID, buyer).where(APP_ORDER.ID.eq(order)).execute()).isOne();
        dsl.update(APP_ORDER).set(APP_ORDER.USER_ID, seller).where(APP_ORDER.ID.eq(order)).execute();
        assertThat(auctions.save(auction()).getId()).isNotNull();
    }

    @Test void existingCheckoutSeatMapsAndPrivateOrderReadsRemainCompatible() {
        auctions.save(auction());
        TicketRepository tickets = new TicketRepository(dsl);
        OrderRepository orders = new OrderRepository(dsl);
        var checkout = new OrderService(orders, new UserRepository(dsl), tickets,
                new OfferRepository(dsl), new SeatRepository(dsl), new ActivityRepository(dsl));
        assertThat(tickets.findPurchasedSeatIdsByActivityId(activity)).containsExactly(seat);
        assertThat(tickets.findStatusesByActivityId(activity)).containsEntry(seat, TicketStatus.SOLD);
        assertThat(orders.findByIdAsResponseForUser(order, seller).orElseThrow().tickets()).hasSize(1);
        assertThat(orders.findByIdAsResponseForUser(order, buyer)).isEmpty();
        assertThatThrownBy(() -> transactions.execute(status -> checkout.checkout(buyer, activity, java.util.List.of(seat))))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("already sold");
        assertThat(dsl.fetchCount(APP_ORDER)).isOne();
        var response = transactions.execute(status -> checkout.checkout(buyer, activity, java.util.List.of(otherSeat)));
        assertThat(response).isNotNull();
        assertThat(tickets.findPurchasedSeatIdsByActivityId(activity)).containsExactlyInAnyOrder(seat, otherSeat);
        assertThat(orders.findByUserId(buyer)).hasSize(1);
        assertThat(orders.findByIdAsResponseForUser(order, seller)).isPresent();
    }

    private Auction auction() {
        Auction auction = new Auction();
        auction.setTicket(ticketRef(ticket));
        auction.setSeller(user(seller));
        auction.setOriginalPrice(new BigDecimal("100"));
        auction.setStartingPrice(new BigDecimal("0.10"));
        auction.setCurrentPrice(new BigDecimal("0.10"));
        auction.setMinimumIncrement(new BigDecimal("0.01"));
        auction.setCreatedAt(now);
        auction.setEndsAt(now.plusDays(1));
        auction.setStatus(AuctionStatus.ACTIVE);
        return auction;
    }

    private AuctionBid bid(Auction auction, AuctionBidType type, String amount, LocalDateTime placedAt) {
        AuctionBid bid = new AuctionBid();
        bid.setAuction(auction); bid.setUser(user(buyer)); bid.setType(type);
        bid.setAmount(new BigDecimal(amount)); bid.setPlacedAt(placedAt);
        return bids.insert(bid);
    }

    private static User user(UUID id) { User user = new User(); user.setId(id); return user; }
    private static Ticket ticketRef(UUID id) { Ticket ticket = new Ticket(); ticket.setId(id); return ticket; }
    private static void await(CountDownLatch latch) {
        try { if (!latch.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("fixture timed out"); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new IllegalStateException(exception); }
    }

    private int mutateTicket(String operation, UUID newOrder) {
        return switch (operation) {
            case "transfer" -> dsl.update(TICKET).set(TICKET.ORDER_ID, newOrder).where(TICKET.ID.eq(ticket)).execute();
            case "use" -> dsl.update(TICKET).set(TICKET.STATUS, "USED").where(TICKET.ID.eq(ticket)).execute();
            case "delete" -> dsl.deleteFrom(TICKET).where(TICKET.ID.eq(ticket)).execute();
            default -> throw new IllegalArgumentException(operation);
        };
    }

    private UUID paidOrder(UUID owner) {
        UUID id = UUID.randomUUID();
        dsl.insertInto(APP_ORDER).set(APP_ORDER.ID, id).set(APP_ORDER.USER_ID, owner).set(APP_ORDER.STATUS, "PAID")
                .set(APP_ORDER.CREATED_AT, now).set(APP_ORDER.TOTAL_PRICE, new java.math.BigDecimal("100.0")).execute();
        return id;
    }

    private void fixture() {
        for (UUID id : java.util.List.of(seller, buyer)) dsl.insertInto(APP_USER).set(APP_USER.ID, id)
                .set(APP_USER.EMAIL, id + "@example.invalid").set(APP_USER.PASSWORD, "unused-hash")
                .set(APP_USER.NAME, "Test").set(APP_USER.SURNAME, "User").set(APP_USER.ROLE, "ROLE_CUSTOMER").execute();
        UUID category = UUID.randomUUID(); UUID hall = UUID.randomUUID();
        dsl.insertInto(ACTIVITY_CATEGORY).set(ACTIVITY_CATEGORY.ID, category).set(ACTIVITY_CATEGORY.NAME, "Test").execute();
        dsl.insertInto(HALL).set(HALL.ID, hall).set(HALL.NAME, "Test hall").set(HALL.ADDRESS, "Test street").set(HALL.CITY, "Prague").execute();
        dsl.insertInto(ACTIVITY).set(ACTIVITY.ID, activity).set(ACTIVITY.NAME, "Test event")
                .set(ACTIVITY.DATE, LocalDate.of(2027, 1, 1)).set(ACTIVITY.START_TIME, LocalTime.NOON)
                .set(ACTIVITY.END_TIME, LocalTime.of(14, 0)).set(ACTIVITY.ACTIVITY_CATEGORY_ID, category).set(ACTIVITY.HALL_ID, hall).execute();
        int number = 1;
        for (UUID id : java.util.List.of(seat, otherSeat)) dsl.insertInto(SEAT).set(SEAT.ID, id)
                .set(SEAT.ROW_NUMBER, 1).set(SEAT.SEAT_NUMBER, number++).set(SEAT.HALL_ID, hall).execute();
        dsl.insertInto(OFFER).set(OFFER.ID, offer).set(OFFER.ACTIVITY_ID, activity).set(OFFER.TYPE, "STANDARD").set(OFFER.PRICE, new java.math.BigDecimal("100.0")).execute();
        for (UUID id : java.util.List.of(seat, otherSeat)) dsl.insertInto(DSL.table("offer_seat"))
                .columns(DSL.field("offer_id", UUID.class), DSL.field("seat_id", UUID.class)).values(offer, id).execute();
        dsl.insertInto(APP_ORDER).set(APP_ORDER.ID, order).set(APP_ORDER.USER_ID, seller).set(APP_ORDER.STATUS, "PAID")
                .set(APP_ORDER.CREATED_AT, now).set(APP_ORDER.TOTAL_PRICE, new java.math.BigDecimal("100.0")).execute();
        dsl.insertInto(TICKET).set(TICKET.ID, ticket).set(TICKET.ORDER_ID, order).set(TICKET.SEAT_ID, seat)
                .set(TICKET.OFFER_ID, offer).set(TICKET.STATUS, "SOLD").execute();
    }
}
