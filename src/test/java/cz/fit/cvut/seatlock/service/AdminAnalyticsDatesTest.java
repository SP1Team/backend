package cz.fit.cvut.seatlock.service;
import org.junit.jupiter.api.Test;
import java.time.*;
import static org.assertj.core.api.Assertions.*;
class AdminAnalyticsDatesTest {
    final LocalDate today=LocalDate.of(2026,12,15);
    @Test void defaultsAndEqualPreviousCalendarInterval() {
        var range=AdminAnalyticsService.range(null,null,today);
        assertThat(range.from()).isEqualTo(today.minusDays(29));
        assertThat(range.previousFrom()).isEqualTo(today.minusDays(59));
        assertThat(range.previousTo()).isEqualTo(today.minusDays(30));
    }
    @Test void rejectsMissingReversedFutureTooLongAndTooOldRanges() {
        for (var dates:new LocalDate[][]{{null,today},{today,null},{today,today.minusDays(1)},{today,today.plusDays(1)},
                {today.minusDays(366),today},{LocalDate.of(1899,12,31),LocalDate.of(1900,1,1)}})
            assertThatThrownBy(()->AdminAnalyticsService.range(dates[0],dates[1],today)).hasMessageContaining("366");
        assertThat(AdminAnalyticsService.range(today.minusDays(365),today,today)).isNotNull();
    }
}
