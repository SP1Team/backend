package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.exception.AuctionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.time.*;
import static org.assertj.core.api.Assertions.*;

class AuctionTimingTest {
    private final LocalDateTime now = LocalDateTime.of(2026, 12, 12, 12, 0);
    @ParameterizedTest @CsvSource({"48,24", "28,24", "20,16", "12,8", "6,2"})
    void acceptsTheExactInclusiveMaximumAndRejectsOneSecondBeyond(long hours, long max) {
        var event = now.plusHours(hours).atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Europe/Prague")).toLocalDateTime();
        assertThat(AuctionTiming.endAt(now, event, max * 3600)).isEqualTo(now.plusHours(max));
        assertThatThrownBy(() -> AuctionTiming.endAt(now, event, max * 3600 + 1)).isInstanceOf(AuctionException.class);
    }
    @Test void fourHourBoundaryIsStrictAndSmallPositiveDurationsAreAccepted() {
        var event = now.plusHours(4).atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Europe/Prague")).toLocalDateTime();
        assertThatThrownBy(() -> AuctionTiming.endAt(now, event, 1)).isInstanceOfSatisfying(AuctionException.class,
                e -> assertThat(e.getCode()).isEqualTo("EVENT_TOO_CLOSE"));
        assertThat(AuctionTiming.endAt(now, event.plusSeconds(1), 1)).isEqualTo(now.plusSeconds(1));
        assertThatThrownBy(() -> AuctionTiming.endAt(now, event.plusHours(1), 0)).isInstanceOf(AuctionException.class);
    }
    @ParameterizedTest @CsvSource({"2027-03-28T00:00:00,2027-03-28T08:00:00", "2027-10-31T00:00:00,2027-10-31T07:00:00"})
    void eventSafetyWindowUsesFourRealHoursAcrossPragueClockChanges(String utcNow, String eventLocal) {
        var instantNow = LocalDateTime.parse(utcNow);
        var local = LocalDateTime.parse(eventLocal);
        // Both calendar examples start six elapsed hours in the future, leaving two for auction.
        assertThat(AuctionTiming.endAt(instantNow, local, 7200)).isEqualTo(instantNow.plusHours(2));
        assertThatThrownBy(() -> AuctionTiming.endAt(instantNow, local, 7201)).isInstanceOf(AuctionException.class);
    }
}
