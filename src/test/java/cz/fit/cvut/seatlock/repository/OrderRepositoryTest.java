package cz.fit.cvut.seatlock.repository;

import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jooq.tools.jdbc.MockConnection;
import org.jooq.tools.jdbc.MockResult;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class OrderRepositoryTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void filtersOrdersByOwnerPeriodCityCategoryAndInclusiveEventDatesInSql(boolean past) {
        UUID userId = UUID.randomUUID();
        var filter = cz.fit.cvut.seatlock.dto.OrderSearchFilter.parse("Prague", "Concerts", "2027-05", "2027-06");
        var connection = new MockConnection(context -> {
            String sql = context.sql();
            assertThat(sql).contains("\"app_order\".\"user_id\" =", "\"hall\".\"city\"", "\"activity_category\".\"name\"",
                    "\"activity\".\"date\" >=", "\"activity\".\"date\" <=");
            assertThat(Arrays.stream(context.bindings()).map(Object::toString).toList())
                    .contains(userId.toString(), java.time.LocalDate.now(java.time.ZoneId.of("Europe/Prague")).toString(),
                            "Prague", "Concerts", "2027-05-01", "2027-06-30");
            assertThat(sql).contains(past ? "order by max(" : "order by min(").doesNotContain("select distinct");
            assertThat(Arrays.asList(context.bindings())).contains(past ? "PAST" : "UPCOMING");
            assertThat(sql).contains("\"order_membership\".\"order_id\" =",
                    "\"order_activity\".\"date\" >= cast(? as date)");
            return new MockResult[]{new MockResult(0, DSL.using(SQLDialect.POSTGRES).newResult())};
        });
        var repository = new OrderRepository(DSL.using(connection, SQLDialect.POSTGRES));
        assertThat(past ? repository.findPastByUserId(userId, filter) : repository.findUpcomingByUserId(userId, filter)).isEmpty();
    }

    @Test
    void orderDetailsAlwaysIncludeTheUserPredicate() {
        UUID orderId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        var connection = new MockConnection(context -> {
            String where = context.sql().substring(context.sql().lastIndexOf("where"));
            assertThat(where).contains("\"user_id\"");
            assertThat(Arrays.stream(context.bindings()).map(Object::toString).toList())
                    .contains(orderId.toString(), userId.toString());
            return new MockResult[]{new MockResult(0, DSL.using(SQLDialect.POSTGRES).newResult())};
        });
        var repository = new OrderRepository(DSL.using(connection, SQLDialect.POSTGRES));

        assertThat(repository.findByIdAsResponseForUser(orderId, userId)).isEmpty();
    }

    @Test
    void missingUserCannotFallBackToAnUnscopedRead() {
        AtomicBoolean queried = new AtomicBoolean();
        var connection = new MockConnection(context -> {
            queried.set(true);
            return new MockResult[0];
        });
        var repository = new OrderRepository(DSL.using(connection, SQLDialect.POSTGRES));

        assertThatNullPointerException().isThrownBy(() -> repository.findByIdAsResponseForUser(UUID.randomUUID(), null));
        assertThat(queried).isFalse();
    }
}
