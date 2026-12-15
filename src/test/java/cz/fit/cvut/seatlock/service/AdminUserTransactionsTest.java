package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.exception.AdminUserException;
import cz.fit.cvut.seatlock.repository.AdminUserRepository;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** Isolated in-memory H2 database. No application context or configured datasource is started. */
class AdminUserTransactionsTest {
    private AnnotationConfigApplicationContext context;
    private DSLContext dsl;
    private AdminUserService service;
    private final UUID adminId = UUID.randomUUID();
    private final UUID targetId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(Config.class);
        dsl = context.getBean(DSLContext.class);
        service = context.getBean(AdminUserService.class);
        dsl.execute("create table app_user (id uuid primary key, email varchar(255), name varchar(255), surname varchar(255), role varchar(50), account_status varchar(16) not null default 'ACTIVE', restriction_version bigint not null default 0, last_ban_version bigint not null default 0, restriction_synced_version bigint not null default 0)");
        dsl.execute("create table app_order (id uuid primary key, user_id uuid not null references app_user(id), status varchar(50))");
        dsl.execute("create table user_favorite_activity (user_id uuid references app_user(id), activity_id uuid)");
        dsl.execute("create table user_favorite_performer (user_id uuid references app_user(id), performer_id uuid)");
        dsl.execute("insert into app_user(id,email,name,surname,role) values (?, 'alice@example.com', 'Alice', 'User', 'ROLE_CUSTOMER')", targetId);
        dsl.execute("insert into user_favorite_activity values (?, ?)", targetId, UUID.randomUUID());
        dsl.execute("insert into user_favorite_performer values (?, ?)", targetId, UUID.randomUUID());
    }

    @AfterEach
    void cleanUp() {
        dsl.execute("drop all objects");
        context.close();
    }

    @Test
    void deletesOnlyAccountAndItsPersonalFavorites() {
        service.delete(adminId, targetId);

        assertThat(count("app_user")).isZero();
        assertThat(count("user_favorite_activity")).isZero();
        assertThat(count("user_favorite_performer")).isZero();
        assertThat(count("app_order")).isZero();
    }

    @Test
    void historicalOrdersAndFavoritesArePreserved() {
        dsl.execute("insert into app_order values (?, ?, 'CANCELLED')", UUID.randomUUID(), targetId);

        assertThatThrownBy(() -> service.delete(adminId, targetId)).isInstanceOfSatisfying(AdminUserException.class,
                ex -> assertThat(ex.getCode()).isEqualTo("USER_HAS_ORDERS"));

        assertThat(count("app_user")).isOne();
        assertThat(count("app_order")).isOne();
        assertThat(count("user_favorite_activity")).isOne();
        assertThat(count("user_favorite_performer")).isOne();
    }

    @Test
    void targetAdministratorAndItsFavoritesArePreserved() {
        dsl.execute("update app_user set role='ROLE_ADMIN' where id=?", targetId);

        assertThatThrownBy(() -> service.delete(adminId, targetId)).isInstanceOfSatisfying(AdminUserException.class,
                ex -> assertThat(ex.getCode()).isEqualTo("ADMIN_DELETE_FORBIDDEN"));

        assertThat(count("app_user")).isOne();
        assertThat(count("user_favorite_activity")).isOne();
        assertThat(count("user_favorite_performer")).isOne();
    }

    @Test
    void unexpectedRelatedDataRollsBackFavoriteDeletion() {
        dsl.execute("create table future_related_data (user_id uuid references app_user(id))");
        dsl.execute("insert into future_related_data values (?)", targetId);

        assertThatThrownBy(() -> service.delete(adminId, targetId)).isInstanceOfSatisfying(AdminUserException.class,
                ex -> assertThat(ex.getCode()).isEqualTo("USER_DELETE_CONFLICT"));

        assertThat(count("app_user")).isOne();
        assertThat(count("future_related_data")).isOne();
        assertThat(count("user_favorite_activity")).isOne();
        assertThat(count("user_favorite_performer")).isOne();
    }

    @Test
    void searchIsLiteralCaseInsensitivePagedAndMinimal() {
        dsl.execute("insert into app_user(id,email,name,surname,role) values (?, 'percent@example.com', '100%_', 'Tester', 'ROLE_CUSTOMER')", UUID.randomUUID());
        dsl.execute("insert into app_user(id,email,name,surname,role) values (?, 'bob@example.com', 'Bob', 'Else', 'ROLE_CUSTOMER')", UUID.randomUUID());

        var alice = service.list(0, 20, " ALICE ");
        assertThat(alice.totalElements()).isOne();
        assertThat(alice.items()).extracting(user -> user.id()).containsExactly(targetId);
        assertThat(service.list(0, 20, "%_").items()).extracting(user -> user.name()).containsExactly("100%_");
        var secondPage = service.list(1, 1, "");
        assertThat(secondPage.items()).extracting(user -> user.email()).containsExactly("bob@example.com");
        assertThat(secondPage.totalElements()).isEqualTo(3);
        assertThat(secondPage.totalPages()).isEqualTo(3);
        assertThat(service.list(3, 1, "").items()).isEmpty();
    }

    private int count(String table) {
        return dsl.fetchCount(DSL.table(table));
    }

    @Configuration
    @EnableTransactionManagement
    static class Config {
        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource("jdbc:h2:mem:admin-users-" + UUID.randomUUID()
                    + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        }

        @Bean
        DSLContext dsl(DataSource source) {
            return DSL.using(new TransactionAwareDataSourceProxy(source), SQLDialect.H2);
        }

        @Bean
        DataSourceTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }

        @Bean
        AdminUserRepository repository(DSLContext dsl) {
            return new AdminUserRepository(dsl);
        }

        @Bean
        AdminUserService service(AdminUserRepository repository) {
            return new AdminUserService(repository, mock(AuthService.class));
        }
    }
}
