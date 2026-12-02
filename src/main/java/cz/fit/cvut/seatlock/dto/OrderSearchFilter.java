package cz.fit.cvut.seatlock.dto;

import java.time.LocalDate;
import java.time.YearMonth;

/** Event dates, inclusive. Month-only boundaries expand on the server, not in the model. */
public record OrderSearchFilter(String city, String category, LocalDate dateFrom, LocalDate dateTo) {
    public OrderSearchFilter {
        city = clean(city);
        category = clean(category);
        if (dateFrom != null && dateTo != null && dateFrom.isAfter(dateTo)) {
            throw new IllegalArgumentException("dateFrom must be before or equal to dateTo");
        }
    }

    public static OrderSearchFilter parse(String city, String category, String dateFrom, String dateTo) {
        String from = clean(dateFrom), to = clean(dateTo);
        LocalDate start = boundary(from, false), end = boundary(to, true);
        if (isMonth(from) && to == null) end = boundary(from, true);
        if (isMonth(to) && from == null) start = boundary(to, false);
        return new OrderSearchFilter(city, category, start, end);
    }

    public boolean isEmpty() {
        return city == null && category == null && dateFrom == null && dateTo == null;
    }

    private static LocalDate boundary(String value, boolean end) {
        if (value == null) return null;
        if (isMonth(value)) {
            YearMonth month = YearMonth.parse(value);
            return end ? month.atEndOfMonth() : month.atDay(1);
        }
        return LocalDate.parse(value);
    }

    private static boolean isMonth(String value) {
        return value != null && value.matches("[0-9]{4}-[0-9]{2}");
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
