package cz.fit.cvut.seatlock.repository;

import cz.fit.cvut.seatlock.dto.AdminUserResponse;
import lombok.RequiredArgsConstructor;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static cz.fit.cvut.seatlock.generated.Tables.*;

@Repository
@RequiredArgsConstructor
public class AdminUserRepository {
    private final DSLContext dsl;

    public List<AdminUserResponse> findPage(int page, int size, String query, String status) {
        return dsl.select(APP_USER.ID, APP_USER.EMAIL, APP_USER.NAME, APP_USER.SURNAME, APP_USER.ROLE, APP_USER.ACCOUNT_STATUS, APP_USER.RESTRICTION_VERSION)
                .from(APP_USER)
                .where(searchCondition(query, status))
                .orderBy(APP_USER.EMAIL.asc(), APP_USER.ID.asc())
                .limit(size)
                .offset(Math.multiplyExact(page, size))
                .fetch(this::toResponse);
    }

    public long count(String query, String status) {
        return dsl.selectCount().from(APP_USER).where(searchCondition(query, status)).fetchOne(0, long.class);
    }

    /** Locks the parent row so a concurrent order/favorite insert cannot slip past the checks. */
    public Optional<AdminUserResponse> findByIdForUpdate(UUID id) {
        return dsl.select(APP_USER.ID, APP_USER.EMAIL, APP_USER.NAME, APP_USER.SURNAME, APP_USER.ROLE, APP_USER.ACCOUNT_STATUS, APP_USER.RESTRICTION_VERSION)
                .from(APP_USER)
                .where(APP_USER.ID.eq(id))
                .forUpdate()
                .fetchOptional(this::toResponse);
    }

    public boolean hasOrders(UUID id) {
        return dsl.fetchExists(dsl.selectOne().from(APP_ORDER).where(APP_ORDER.USER_ID.eq(id)));
    }

    public void deleteFavorites(UUID id) {
        dsl.deleteFrom(USER_FAVORITE_ACTIVITY).where(USER_FAVORITE_ACTIVITY.USER_ID.eq(id)).execute();
        dsl.deleteFrom(USER_FAVORITE_PERFORMER).where(USER_FAVORITE_PERFORMER.USER_ID.eq(id)).execute();
    }

    public boolean delete(UUID id) {
        return dsl.deleteFrom(APP_USER).where(APP_USER.ID.eq(id)).execute() == 1;
    }

    private Condition searchCondition(String query, String status) {
        Condition state = "ALL".equals(status) ? DSL.noCondition() : APP_USER.ACCOUNT_STATUS.eq(status);
        if (query.isEmpty()) return state;
        // containsIgnoreCase escapes SQL LIKE wildcards; user input remains a literal substring.
        return state.and(APP_USER.EMAIL.containsIgnoreCase(query)
                .or(APP_USER.NAME.containsIgnoreCase(query))
                .or(APP_USER.SURNAME.containsIgnoreCase(query)));
    }

    private AdminUserResponse toResponse(Record record) {
        return new AdminUserResponse(record.get(APP_USER.ID), record.get(APP_USER.EMAIL),
                record.get(APP_USER.NAME), record.get(APP_USER.SURNAME), record.get(APP_USER.ROLE),
                record.get(APP_USER.ACCOUNT_STATUS), record.get(APP_USER.RESTRICTION_VERSION));
    }
}
