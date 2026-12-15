package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import cz.fit.cvut.seatlock.es_documents.PublicActivitySearch;
import cz.fit.cvut.seatlock.repository.ActivityRepository;
import cz.fit.cvut.seatlock.repository.PublicActivityRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static cz.fit.cvut.seatlock.generated.Tables.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Inherits only the disposable PostgreSQL 55439 fixture, never the application's datasource. */
class PublicActivityPostgresTest extends AuctionPostgresFixture {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2035-05-01T10:00:00Z"); // noon in Prague
    private PublicActivityRepository repository;
    private UUID category;
    private UUID secondHall;

    @BeforeEach void publicSetup() {
        repository = new PublicActivityRepository(dsl);
        category = UUID.randomUUID();
        secondHall = UUID.randomUUID();
        dsl.insertInto(ACTIVITY_CATEGORY).set(ACTIVITY_CATEGORY.ID, category).set(ACTIVITY_CATEGORY.NAME, "Concert").execute();
        dsl.insertInto(HALL).set(HALL.ID, secondHall).set(HALL.NAME, "Other Hall")
                .set(HALL.ADDRESS, "Other Street").set(HALL.CITY, "Brno").execute();
    }

    @Test void excludesEndedAtTheBoundaryAndCancelledButKeepsOngoingSoldOutAndUnopenedEvents() {
        UUID ended = add("ended", "2035-05-01", "09:00", "11:59", hall);
        UUID boundary = add("boundary", "2035-05-01", "09:00", "12:00", hall);
        UUID ongoing = add("ongoing", "2035-05-01", "11:00", "13:00", hall);
        UUID unopened = add("unopened", "2035-05-02", "10:00", "12:00", hall);
        UUID cancelled = add("cancelled", "2035-05-03", "10:00", "12:00", hall);
        dsl.update(ACTIVITY).set(ACTIVITY.CANCELLED_AT, LocalDateTime.parse("2035-05-01T09:00"))
                .where(ACTIVITY.ID.eq(cancelled)).execute();
        // The fixture already owns a SOLD ticket: catalogue visibility must not depend on availability.
        dsl.update(ACTIVITY).set(ACTIVITY.DATE, LocalDate.parse("2035-05-01"))
                .set(ACTIVITY.START_TIME, LocalTime.of(10, 0)).set(ACTIVITY.END_TIME, LocalTime.of(15, 0))
                .set(ACTIVITY.ACTIVITY_CATEGORY_ID, category).where(ACTIVITY.ID.eq(activity)).execute();

        var first = repository.findPage(filters(null, null), null, NOW, 0, 2);
        assertThat(first.totalElements()).isEqualTo(3);
        assertThat(first.totalPages()).isEqualTo(2);
        assertThat(first.content()).extracting("id").containsExactly(activity, ongoing);
        var last = repository.findPage(filters(null, null), null, NOW, 1, 2);
        assertThat(last.content()).extracting("id").containsExactly(unopened);
        assertThat(last.pageNumber()).isEqualTo(1);
        var beyond = repository.findPage(filters(null, null), null, NOW, 2, 2);
        assertThat(beyond.content()).isEmpty();
        assertThat(beyond.totalElements()).isEqualTo(3);
        assertThat(beyond.totalPages()).isEqualTo(2);

        var legacy = new ActivityRepository(dsl);
        assertThat(legacy.findById(ended)).isPresent();
        assertThat(legacy.findById(boundary)).isPresent();
        assertThat(legacy.findAll(0, 100)).extracting("id").contains(ended, boundary, cancelled);
        assertThat(legacy.findWithFilters(null, null, null, null, null, "Concert", null))
                .extracting("id").contains(ended, boundary, cancelled);
    }

    @Test void sortsTiesByIdAndAppliesAllFiltersBeforeCountAndPageWithCitiesAcrossEveryPage() {
        List<UUID> matching = new ArrayList<>();
        for (int i = 0; i < 205; i++) matching.add(add("match-" + i, "2035-05-02", "15:00", "17:00", i == 204 ? secondHall : hall));
        UUID tooEarly = add("early", "2035-05-02", "10:00", "12:00", hall);
        UUID outside = add("outside", "2035-05-03", "15:00", "17:00", hall);
        var input = new ActivitySearchRequest("matches", LocalDate.parse("2035-05-02"),
                LocalDate.parse("2035-05-02"), LocalDate.parse("2035-05-02"), LocalTime.of(14, 0), "Concert", "Prague");
        List<UUID> textMatches = new ArrayList<>(matching);
        textMatches.add(tooEarly);
        textMatches.add(outside);
        var page = repository.findPage(input, textMatches, NOW, 2, 100);
        var sorted = matching.stream().filter(id -> !id.equals(matching.getLast()))
                .sorted(Comparator.comparing(UUID::toString)).toList();
        assertThat(page.totalElements()).isEqualTo(204);
        assertThat(page.totalPages()).isEqualTo(3);
        assertThat(page.content()).extracting("id").containsExactlyElementsOf(sorted.subList(200, 204));
        assertThat(repository.findCities(input, textMatches, NOW)).containsExactly("Brno", "Prague");
        assertThat(repository.findPage(input, List.of(), NOW, 0, 100).totalElements()).isZero();
        assertThat(repository.findCities(input, List.of(), NOW)).isEmpty();
    }

    @Test void usesPragueDaylightSavingTransitionsRatherThanJvmOrDatabaseTimezone() {
        UUID spring = add("spring", "2035-03-25", "01:00", "03:30", hall);
        // Prague switches to summer time on this date; 03:30 local is 01:30 UTC.
        var before = OffsetDateTime.parse("2035-03-25T01:29:59Z");
        var atEnd = before.plusSeconds(1);
        assertThat(repository.findPage(filters(null, null), null, before, 0, 100).content()).extracting("id").contains(spring);
        assertThat(repository.findPage(filters(null, null), null, atEnd, 0, 100).content()).extracting("id").doesNotContain(spring);
        UUID autumn = add("autumn", "2035-10-28", "01:00", "03:30", hall);
        var winterEnd = OffsetDateTime.parse("2035-10-28T02:30:00Z");
        assertThat(repository.findPage(filters(null, null), null, winterEnd.minusSeconds(1), 0, 100).content())
                .extracting("id").contains(autumn);
        assertThat(repository.findPage(filters(null, null), null, winterEnd, 0, 100).content()).extracting("id").doesNotContain(autumn);
    }

    @Test void serviceUsesOneReadOnlyRepeatableReadSnapshotAndRejectsInvalidPagingBeforeReading() throws Exception {
        var search = mock(PublicActivitySearch.class);
        var publicService = proxy(new PublicActivityService(repository, search), PublicActivityService.class);
        UUID first = add("first", "2035-05-02", "15:00", "17:00", hall);
        UUID concurrent = UUID.randomUUID();
        when(search.matchingIds(null)).thenAnswer(invocation -> {
            assertThat(dsl.fetchSingle("show transaction_isolation").get(0, String.class)).isEqualTo("repeatable read");
            assertThat(dsl.fetchSingle("show transaction_read_only").get(0, String.class)).isEqualTo("on");
            try (var connection = source.getConnection(); var insert = connection.prepareStatement(
                    "insert into activity(id,name,date,start_time,end_time,hall_id,activity_category_id) values(?,?,'2035-05-02','16:00','18:00',?,?)")) {
                insert.setObject(1, concurrent); insert.setString(2, "concurrent");
                insert.setObject(3, hall); insert.setObject(4, category); insert.executeUpdate();
            }
            return null;
        });
        var page = publicService.getActivities(0, 100, filters(null, null));
        assertThat(page.content()).extracting("id").containsExactly(first);
        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(repository.findPage(filters(null, null), null, NOW, 0, 100).totalElements()).isEqualTo(2);
        clearInvocations(search);
        assertThatThrownBy(() -> publicService.getActivities(-1, 10, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> publicService.getActivities(0, 101, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> publicService.getActivities(0, 0, null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(search);
    }

    private ActivitySearchRequest filters(String text, String city) {
        return new ActivitySearchRequest(text, null, null, null, null, "Concert", city);
    }

    private UUID add(String name, String date, String start, String end, UUID eventHall) {
        UUID id = UUID.randomUUID();
        dsl.insertInto(ACTIVITY).set(ACTIVITY.ID, id).set(ACTIVITY.NAME, name)
                .set(ACTIVITY.DATE, LocalDate.parse(date)).set(ACTIVITY.START_TIME, LocalTime.parse(start))
                .set(ACTIVITY.END_TIME, LocalTime.parse(end)).set(ACTIVITY.HALL_ID, eventHall)
                .set(ACTIVITY.ACTIVITY_CATEGORY_ID, category).execute();
        return id;
    }
}
