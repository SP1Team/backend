package cz.fit.cvut.seatlock.repository;

import cz.fit.cvut.seatlock.domain.Activity;
import cz.fit.cvut.seatlock.dto.ActivityPage;
import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import lombok.RequiredArgsConstructor;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static cz.fit.cvut.seatlock.generated.Tables.*;

/** Public catalogue scope; historical and management queries retain their existing behaviour. */
@Repository
@RequiredArgsConstructor
public class PublicActivityRepository {
    private final DSLContext dsl;

    public OffsetDateTime now() {
        return dsl.select(DSL.field("clock_timestamp()", OffsetDateTime.class))
                .fetchSingle(0, OffsetDateTime.class);
    }

    public ActivityPage findPage(ActivitySearchRequest input, List<UUID> matchingIds,
                                 OffsetDateTime now, int page, int size) {
        Condition condition = filters(input, matchingIds, now, false);
        long total = dsl.select(DSL.count().cast(Long.class))
                .from(ACTIVITY)
                .join(HALL).on(ACTIVITY.HALL_ID.eq(HALL.ID))
                .join(ACTIVITY_CATEGORY).on(ACTIVITY.ACTIVITY_CATEGORY_ID.eq(ACTIVITY_CATEGORY.ID))
                .where(condition)
                .fetchSingle(0, Long.class);
        List<Activity> content = dsl.select(ACTIVITY.fields())
                .from(ACTIVITY)
                .join(HALL).on(ACTIVITY.HALL_ID.eq(HALL.ID))
                .join(ACTIVITY_CATEGORY).on(ACTIVITY.ACTIVITY_CATEGORY_ID.eq(ACTIVITY_CATEGORY.ID))
                .where(condition)
                .orderBy(ACTIVITY.DATE.asc(), ACTIVITY.START_TIME.asc(), ACTIVITY.ID.asc())
                .limit(size)
                .offset((long) page * size)
                .fetchInto(Activity.class);
        return new ActivityPage(content, total, (int) ((total + size - 1) / size), page);
    }

    public List<String> findCities(ActivitySearchRequest input, List<UUID> matchingIds, OffsetDateTime now) {
        return dsl.selectDistinct(HALL.CITY)
                .from(ACTIVITY)
                .join(HALL).on(ACTIVITY.HALL_ID.eq(HALL.ID))
                .join(ACTIVITY_CATEGORY).on(ACTIVITY.ACTIVITY_CATEGORY_ID.eq(ACTIVITY_CATEGORY.ID))
                .where(filters(input, matchingIds, now, true)
                        .and(HALL.CITY.isNotNull()).and(HALL.CITY.ne("")))
                .orderBy(HALL.CITY.asc())
                .fetchInto(String.class);
    }

    private Condition filters(ActivitySearchRequest input, List<UUID> matchingIds,
                              OffsetDateTime now, boolean ignoreCity) {
        // The same instant and predicate are used for both the count and page, including today's end time.
        Condition condition = ACTIVITY.CANCELLED_AT.isNull().and(DSL.field(
                "({0} + {1}) at time zone 'Europe/Prague'", OffsetDateTime.class,
                ACTIVITY.DATE, ACTIVITY.END_TIME).gt(now));
        if (matchingIds != null) condition = condition.and(ACTIVITY.ID.in(matchingIds));
        if (input.date() != null) condition = condition.and(ACTIVITY.DATE.eq(input.date()));
        if (input.dateFrom() != null) condition = condition.and(ACTIVITY.DATE.ge(input.dateFrom()));
        if (input.dateTo() != null) condition = condition.and(ACTIVITY.DATE.le(input.dateTo()));
        if (input.startTime() != null) condition = condition.and(ACTIVITY.START_TIME.ge(input.startTime()));
        if (input.category() != null) condition = condition.and(ACTIVITY_CATEGORY.NAME.eq(input.category()));
        if (!ignoreCity && input.city() != null) condition = condition.and(HALL.CITY.eq(input.city()));
        return condition;
    }
}
