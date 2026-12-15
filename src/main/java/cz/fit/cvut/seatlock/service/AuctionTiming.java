package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.exception.AuctionException;
import org.springframework.http.HttpStatus;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Auction timestamps are UTC; the existing event calendar stores Prague wall time. */
final class AuctionTiming {
    private AuctionTiming() {}

    static LocalDateTime endAt(LocalDateTime nowUtc, LocalDateTime eventLocal, long seconds) {
        if (seconds <= 0 || seconds > 86400)
            throw new AuctionException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Duration must be between 1 and 86400 seconds");
        var eventStart = eventLocal.atZone(ZoneId.of("Europe/Prague")).toInstant();
        var latestEnd = LocalDateTime.ofInstant(eventStart.minusSeconds(14400), ZoneOffset.UTC);
        if (!latestEnd.isAfter(nowUtc)) throw new AuctionException(HttpStatus.CONFLICT, "EVENT_TOO_CLOSE",
                "Event must start more than four hours from now");
        var end = nowUtc.plusSeconds(seconds);
        if (end.isAfter(latestEnd)) throw new AuctionException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                "Duration exceeds the event's four-hour safety window");
        return end;
    }
}
