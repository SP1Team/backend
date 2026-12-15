package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.domain.enums.AccountStatus;
import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.*;
import cz.fit.cvut.seatlock.repository.*;
import liquibase.*;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.Field;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;

import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Full Liquibase schema and real jOOQ/transactions, exclusively in a fresh in-memory H2 database. */
class UserModerationIntegrationTest {
    AnnotationConfigApplicationContext context;
    DSLContext dsl;
    UserModerationRepository repository;
    UserModerationService moderation;
    UUID actor = UUID.randomUUID();
    UUID target = UUID.randomUUID();

    @BeforeEach void setUp() throws Exception {
        context = new AnnotationConfigApplicationContext(Config.class);
        var source = context.getBean(DataSource.class);
        try (var connection = source.getConnection(); var migration = new Liquibase("db/changelog/changelog-master.xml",
                new ClassLoaderResourceAccessor(), new JdbcConnection(connection))) {
            migration.update(new Contexts(), new LabelExpression());
        }
        dsl=context.getBean(DSLContext.class);repository=context.getBean(UserModerationRepository.class);
        moderation=context.getBean(UserModerationService.class);
        dsl.insertInto(APP_USER).set(APP_USER.ID,target).set(APP_USER.EMAIL,"target@example.invalid")
                .set(APP_USER.PASSWORD,"unused-hash").set(APP_USER.NAME,"Target").set(APP_USER.SURNAME,"User")
                .set(APP_USER.COUNTRY_CODE,"420").set(APP_USER.PHONE_NUMBER,"777123456").set(APP_USER.ROLE,"ROLE_CUSTOMER").execute();
    }
    @AfterEach void cleanUp(){dsl.execute("drop all objects");context.close();}

    @Test void migratedDefaultsAndGeneratedJooqMetadataMatchAndProfileDoesNotExposeReason(){
        var user=context.getBean(UserRepository.class).findById(target).orElseThrow();
        assertThat(user.getAccountStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(user.getRestrictionVersion()).isZero();
        assertThat(dsl.selectFrom(APP_USER).fetchOne().getAccountStatus()).isEqualTo("ACTIVE");
        var actual=dsl.meta().getTables("app_user").stream().filter(t->"public".equals(t.getSchema().getName())).findFirst().orElseThrow();
        assertThat(Arrays.stream(APP_USER.fields()).map(Field::getName).toList())
                .containsExactlyElementsOf(Arrays.stream(actual.fields()).map(Field::getName).toList());
        for (String name:List.of("account_status","restriction_version","last_ban_version","restriction_synced_version")) {
            assertThat(actual.field(name).getDataType().nullable()).isFalse();
            assertThat(APP_USER.field(name).getDataType().getType()).isEqualTo(actual.field(name).getType());
        }
        moderation.change(actor,target,true,"Internal investigation",0);
        var profile=new UserService(context.getBean(UserRepository.class),null,null).me("target@example.invalid");
        assertThat(profile.status()).isEqualTo("BANNED");
        assertThat(Arrays.stream(UserResponse.class.getRecordComponents()).map(c->c.getName())).doesNotContain("reason","history");
    }

    @Test void auditIsAtomicIdempotentAndSurvivesAccountDeletion(){
        moderation.change(actor,target,true,"  Private reason  ",0);
        moderation.change(actor,target,true,"Ignored repeat",0);
        assertThat(repository.history(target)).hasSize(1);
        assertThat(repository.history(target).getFirst().reason()).isEqualTo("Private reason");
        assertThat(repository.find(target).orElseThrow().result().synchronizationPending()).isTrue();
        moderation.change(actor,target,false,null,1);
        assertThat(repository.find(target).orElseThrow()).extracting(UserRestriction::status,UserRestriction::restrictionVersion,UserRestriction::lastBanVersion)
                .containsExactly("ACTIVE",2L,1L);
        assertThat(repository.history(target)).hasSize(2).allSatisfy(e->assertThat(e.actorId()).isEqualTo(actor));
        dsl.deleteFrom(APP_USER).where(APP_USER.ID.eq(target)).execute();
        assertThat(repository.history(target)).hasSize(2);
    }

    @Test void protectsAdminsSelfReasonAndOptimisticVersion(){
        assertThatThrownBy(()->moderation.change(target,target,true,"Reason",0)).isInstanceOfSatisfying(AdminUserException.class,e->assertThat(e.getCode()).isEqualTo("SELF_BAN_FORBIDDEN"));
        assertThatThrownBy(()->moderation.change(actor,target,true," ",0)).isInstanceOf(AdminUserException.class);
        assertThatThrownBy(()->moderation.change(actor,target,true,"Reason",4)).isInstanceOfSatisfying(AdminUserException.class,e->assertThat(e.getCode()).isEqualTo("USER_STATUS_CONFLICT"));
        dsl.update(APP_USER).set(APP_USER.ROLE,"ROLE_ADMIN").where(APP_USER.ID.eq(target)).execute();
        assertThatThrownBy(()->moderation.change(actor,target,true,"Reason",0)).isInstanceOfSatisfying(AdminUserException.class,e->assertThat(e.getCode()).isEqualTo("ADMIN_BAN_FORBIDDEN"));
        assertThatThrownBy(()->moderation.change(actor,target,false,null,0)).isInstanceOf(AdminUserException.class);
        assertThat(repository.history(target)).isEmpty();
    }

    @Test void statusFilterCountsTheWholeDatasetBeforePaging(){
        for(int i=0;i<5;i++) dsl.insertInto(APP_USER).set(APP_USER.ID,UUID.randomUUID()).set(APP_USER.EMAIL,"user"+i+"@example.invalid")
                .set(APP_USER.PASSWORD,"hash").set(APP_USER.NAME,"Other").set(APP_USER.SURNAME,"User").set(APP_USER.ROLE,"ROLE_CUSTOMER").execute();
        moderation.change(actor,target,true,"Reason",0);
        var service=new AdminUserService(new AdminUserRepository(dsl),null);
        var page=service.list(0,1,"","BANNED");
        assertThat(page.totalElements()).isOne();assertThat(page.items()).extracting(AdminUserResponse::id).containsExactly(target);
        assertThat(service.list(0,1,"","ACTIVE").totalElements()).isEqualTo(5);
    }

    @Test void profileUpdateCannotResetConcurrentModerationAndCheckoutReadsCurrentState(){
        var users=context.getBean(UserRepository.class);
        User stale=users.findById(target).orElseThrow();
        moderation.change(actor,target,true,"Reason",0);
        stale.setName("Changed");users.save(stale);
        assertThat(users.findById(target).orElseThrow().getAccountStatus()).isEqualTo(AccountStatus.BANNED);
        var orders=mock(OrderRepository.class);var offers=mock(OfferRepository.class);
        var checkout=new OrderService(orders,users,null,offers,null,null);
        assertThatThrownBy(()->checkout.checkout(target,UUID.randomUUID(),List.of(UUID.randomUUID()))).isInstanceOf(AccountBannedException.class);
        verifyNoInteractions(orders,offers);
    }

    @Test void checkoutWaitsUntilUnbanCleanupIsConfirmed() {
        moderation.change(actor,target,true,"Reason",0);
        moderation.change(actor,target,false,null,1);
        var checkout=new OrderService(null,context.getBean(UserRepository.class),null,null,null,null);
        assertThatThrownBy(()->checkout.checkout(target,UUID.randomUUID(),List.of(UUID.randomUUID())))
                .isInstanceOf(RestrictionSyncPendingException.class);
        repository.acknowledge(target,2);
        assertThat(context.getBean(UserRepository.class).findById(target).orElseThrow().getRestrictionSyncedVersion()).isEqualTo(2);
    }

    @Test void banWaitsForAnInFlightCheckoutUserLock() throws Exception {
        var transactions=new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
        var locked=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var purchase=executor.submit(()->transactions.execute(status->{
                assertThat(context.getBean(UserRepository.class).findByIdForUpdate(target).orElseThrow().getAccountStatus()).isEqualTo(AccountStatus.ACTIVE);
                locked.countDown();try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){throw new RuntimeException(e);}
                dsl.insertInto(APP_ORDER).set(APP_ORDER.ID,UUID.randomUUID()).set(APP_ORDER.USER_ID,target)
                        .set(APP_ORDER.STATUS,"PAID").set(APP_ORDER.CREATED_AT,java.time.LocalDateTime.now()).set(APP_ORDER.TOTAL_PRICE, new java.math.BigDecimal("10.0")).execute();
                return true;
            }));
            assertThat(locked.await(5,TimeUnit.SECONDS)).isTrue();
            var ban=executor.submit(()->moderation.change(actor,target,true,"Reason",0));
            assertThatThrownBy(()->ban.get(100,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown();assertThat(purchase.get(5,TimeUnit.SECONDS)).isTrue();ban.get(5,TimeUnit.SECONDS);
            assertThat(dsl.fetchCount(APP_ORDER)).isOne();
            assertThat(repository.find(target).orElseThrow().banned()).isTrue();
        } finally {release.countDown();}
    }

    @Test void synchronizationFailureRemainsDurableAndRetriesLatestVersion() throws Exception {
        moderation.change(actor,target,true,"Reason",0);
        var transport=mock(SocketRestrictionClient.class);doThrow(new IllegalStateException("offline")).when(transport).deliver(any());
        var sync=new RestrictionSyncService(repository,transport);
        assertThat(sync.deliver(target).synchronizationPending()).isTrue();assertThat(repository.pending()).contains(target);
        moderation.change(actor,target,false,null,1);doNothing().when(transport).deliver(any());sync.retryPending();
        assertThat(repository.find(target).orElseThrow().synchronizedVersion()).isEqualTo(2);
        repository.acknowledge(target,1);assertThat(repository.find(target).orElseThrow().synchronizedVersion()).isEqualTo(2);
    }

    @Configuration @EnableTransactionManagement static class Config {
        @Bean DataSource dataSource(){return new DriverManagerDataSource("jdbc:h2:mem:moderation-"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000","sa","");}
        @Bean DSLContext dsl(DataSource source){return DSL.using(new TransactionAwareDataSourceProxy(source),SQLDialect.H2);}
        @Bean DataSourceTransactionManager transactionManager(DataSource source){return new DataSourceTransactionManager(source);}
        @Bean UserRepository users(DSLContext dsl){return new UserRepository(dsl);}
        @Bean UserModerationRepository moderationRepository(DSLContext dsl){return new UserModerationRepository(dsl);}
        @Bean UserModerationService moderation(UserModerationRepository repository){return new UserModerationService(repository);}
    }
}
