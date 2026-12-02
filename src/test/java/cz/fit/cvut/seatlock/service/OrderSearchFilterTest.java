package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.OrderSearchFilter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.time.LocalDate;

class OrderSearchFilterTest {
    @ParameterizedTest
    @CsvSource({
            "2027-05,,2027-05-01,2027-05-31",
            ",2027-05,2027-05-01,2027-05-31",
            "2027-05,2027-06,2027-05-01,2027-06-30",
            "2027-05,2027-08,2027-05-01,2027-08-31",
            "2028-02,,2028-02-01,2028-02-29",
            "2027-02,,2027-02-01,2027-02-28",
            "2027-12,2028-01,2027-12-01,2028-01-31",
            "2027-05-10,2027-05-27,2027-05-10,2027-05-27"
    })
    void expandsInclusiveCalendarMonths(String from, String to, String start, String end) {
        var filter = OrderSearchFilter.parse(" Prague ", " Concerts ", from, to);
        assertThat(filter).isEqualTo(new OrderSearchFilter("Prague", "Concerts", LocalDate.parse(start), LocalDate.parse(end)));
    }

    @ParameterizedTest
    @CsvSource({"2027-06,2027-05", "2027-05-28,2027-05-27", "2027-13,", "2027-02-29,", "May,", "2027-05-01,invalid"})
    void rejectsMalformedOrReversedRanges(String from, String to) {
        assertThatThrownBy(() -> OrderSearchFilter.parse(null, null, from, to)).isInstanceOf(RuntimeException.class);
    }
}
