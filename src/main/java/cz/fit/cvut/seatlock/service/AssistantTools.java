package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.Activity;
import cz.fit.cvut.seatlock.domain.ActivityCategory;
import cz.fit.cvut.seatlock.domain.Hall;
import cz.fit.cvut.seatlock.domain.Order;
import cz.fit.cvut.seatlock.domain.Performer;
import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import cz.fit.cvut.seatlock.dto.AssistantEventCard;
import cz.fit.cvut.seatlock.dto.AssistantOrderCard;
import cz.fit.cvut.seatlock.dto.OrderResponse;
import cz.fit.cvut.seatlock.dto.OrderSearchFilter;
import cz.fit.cvut.seatlock.dto.PriceZoneInfo;
import cz.fit.cvut.seatlock.dto.SeatMapResponse;
import cz.fit.cvut.seatlock.dto.SeatMapRow;
import cz.fit.cvut.seatlock.dto.SeatMapTicket;
import cz.fit.cvut.seatlock.repository.ActivityCategoryRepository;
import cz.fit.cvut.seatlock.repository.HallRepository;
import cz.fit.cvut.seatlock.repository.PerformerRepository;
import cz.fit.cvut.seatlock.repository.TicketRepository;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Read-only tools the assistant is allowed to call. Tool text is fed back to the model, while event
 * cards are collected directly from application data in a context belonging to this request.
 * <p>
 * Tools never accept a user id: personal data is resolved from the security context, otherwise the
 * model would be able to read somebody else's orders.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantTools {

    private static final int MAX_ACTIVITIES = AssistantCardCollector.MAX_LIMIT;
    private static final int MAX_ROWS = 25;
    private static final int MAX_ORDERS = AssistantCardCollector.MAX_LIMIT;
    private static final int MAX_FAVORITES = AssistantCardCollector.MAX_LIMIT;

    private static final String NOT_SIGNED_IN =
            "The user is not signed in, so personal data is not available. Ask them to sign in first.";
    private static final String SEARCH_UNAVAILABLE =
            "Search is temporarily unavailable. Suggest filtering by date, city or category instead.";

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private final ActivityService activityService;
    private final OrderService orderService;
    private final FavoriteService favoriteService;
    private final TicketRepository ticketRepository;
    private final HallRepository hallRepository;
    private final ActivityCategoryRepository activityCategoryRepository;
    private final PerformerRepository performerRepository;

    @Tool(name = "search_activities",
            description = "Search Seatlock events (activities) by free text, date range, city and category. "
                    + "Returns five events by default (at most " + MAX_ACTIVITIES + ") with id, name, date, time, city, "
                    + "hall, category and a website URL, and attaches event cards. "
                    + "Use this to find event IDs not already present in the conversation's server-provided cards.")
    public String searchActivities(
            @ToolParam(required = false,
                    description = "Free text matched against event name, description and performers, e.g. 'jazz' (optional)")
            String text,
            @ToolParam(required = false, description = "Earliest event date as yyyy-MM-dd (optional, defaults to today)")
            String dateFrom,
            @ToolParam(required = false, description = "Latest event date as yyyy-MM-dd (optional)")
            String dateTo,
            @ToolParam(required = false, description = "City name exactly as returned by list_cities (optional)")
            String city,
            @ToolParam(required = false, description = "Category name exactly as returned by list_categories (optional)")
            String category,
            @ToolParam(required = false, description = "Number of events to show, default 5, maximum 8. "
                    + "Only increase above 5 if the user explicitly asks for more events.")
            Integer limit,
            @ToolParam(required = false, description = "Number of matching events to skip, default 0. "
                    + "For the next page use the next offset recorded with the previous cards.")
            Integer offset,
            ToolContext toolContext) {

        AssistantCardCollector cards = AssistantCardCollector.from(toolContext);
        int shownLimit = cards.limit(limit);
        int skipped = offset == null ? 0 : Math.max(0, offset);
        cards.showEvents(List.of(), false);

        LocalDate from;
        LocalDate to;
        try {
            from = parseDate(dateFrom);
            to = parseDate(dateTo);
        } catch (DateTimeParseException e) {
            AssistantRequestOutcome.from(toolContext).fail();
            return "Invalid date format, expected yyyy-MM-dd.";
        }
        if (from == null && to == null) {
            from = LocalDate.now();
        }
        if (from != null && to != null && from.isAfter(to)) {
            AssistantRequestOutcome.from(toolContext).fail();
            return "The start date must not be after the end date.";
        }

        ActivitySearchRequest search = new ActivitySearchRequest(
                blankToNull(text), null, from, to, null, blankToNull(category), blankToNull(city));
        cards.searchContext(search);
        List<Activity> activities;
        try {
            activities = activityService.search(search);
        } catch (RuntimeException e) {
            log.warn("Assistant search failed", e);
            AssistantRequestOutcome.from(toolContext).fail();
            return SEARCH_UNAVAILABLE;
        }
        if (activities.isEmpty()) {
            return "No events found for these filters.";
        }

        List<Activity> sorted = activities.stream()
                .sorted(Comparator.comparing(Activity::getDate).thenComparing(Activity::getStartTime)
                        .thenComparing(Activity::getId))
                .toList();
        List<Activity> shown = sorted.stream().skip(skipped).limit(shownLimit).toList();
        if (shown.isEmpty()) {
            return "No more events after offset " + skipped + ". Total matches: " + sorted.size() + '.';
        }

        Map<UUID, Hall> halls = hallsById(shown);
        Map<UUID, ActivityCategory> categories = categoriesById(shown);
        cards.showEvents(shown.stream()
                .map(activity -> AssistantEventCard.from(activity, halls.get(activity.getHallId()), false))
                .toList(), sorted.size() > (long) skipped + shown.size(), skipped + shown.size());

        StringBuilder answer = new StringBuilder("Found ").append(sorted.size()).append(" event(s)");
        if (sorted.size() > shown.size()) {
            answer.append(", showing ").append(shown.size()).append(" starting at offset ").append(skipped);
        }
        answer.append(":\n");
        for (Activity activity : shown) {
            answer.append("- ")
                    .append(formatActivity(activity, halls.get(activity.getHallId()),
                            categories.get(activity.getActivityCategoryId())))
                    .append('\n');
        }
        return answer.toString().stripTrailing();
    }

    @Tool(name = "get_activity_details",
            description = "Full details of one event by id: description, hall address, performers, ticket types "
                    + "with prices and the number of unsold seats. Temporary reservations are not included.")
    public String getActivityDetails(
            @ToolParam(description = "Event id from search_activities or a server-provided card in conversation history") String activityId,
            ToolContext toolContext) {

        UUID id = parseUuid(activityId);
        if (id == null) {
            AssistantRequestOutcome.from(toolContext).fail();
            return "Invalid event id.";
        }

        Activity activity;
        try {
            activity = activityService.getActivityById(id);
        } catch (RuntimeException e) {
            AssistantRequestOutcome.from(toolContext).fail();
            return "Event " + activityId + " was not found.";
        }

        Hall hall = hallRepository.findById(activity.getHallId()).orElse(null);
        ActivityCategory category = activityCategoryRepository.findById(activity.getActivityCategoryId()).orElse(null);
        List<Performer> performers = performerRepository.findAllByActivityIds(List.of(id))
                .getOrDefault(id, List.of());
        SeatOverview seats = loadSeatOverview(id);
        AssistantCardCollector.from(toolContext).focusEvent(AssistantEventCard.from(activity, hall, true));

        StringBuilder answer = new StringBuilder();
        answer.append("Event ").append(activity.getName()).append(" (id=").append(activity.getId()).append(")\n");
        answer.append("URL: ").append(AssistantEventCard.eventUrl(id)).append('\n');
        answer.append("Date: ").append(activity.getDate()).append(' ')
                .append(formatTime(activity.getStartTime())).append('-')
                .append(formatTime(activity.getEndTime())).append('\n');
        answer.append("Category: ").append(category != null ? category.getName() : "unknown").append('\n');
        if (hall != null) {
            answer.append("Hall: ").append(hall.getName()).append(", ")
                    .append(hall.getAddress()).append(", ").append(hall.getCity()).append('\n');
        }
        if (activity.getDescription() != null && !activity.getDescription().isBlank()) {
            answer.append("Description: ").append(activity.getDescription()).append('\n');
        }
        if (!performers.isEmpty()) {
            answer.append("Performers: ")
                    .append(performers.stream().map(Performer::getName).collect(Collectors.joining(", ")))
                    .append('\n');
        }
        answer.append("Ticket types: ").append(formatPrices(seats.priceZones())).append('\n');
        answer.append("Unsold seats: ").append(seats.freeSeats()).append(" of ").append(seats.totalSeats())
                .append(". Temporary reservations are not checked; current availability is shown on the seat map.");
        return answer.toString();
    }

    /** Expands the website card without generating text or checking live seat availability. */
    void showActivityCard(UUID id, ToolContext context) {
        Activity activity = activityService.getActivityById(id);
        Hall hall = hallRepository.findById(activity.getHallId()).orElse(null);
        AssistantCardCollector.from(context).focusEvent(AssistantEventCard.from(activity, hall, true));
    }

    @Tool(name = "get_seat_availability",
            description = "Unsold seats per row with ticket types and prices. Temporary reservations are NOT "
                    + "included. This cannot confirm live availability or adjacent seats for a group and does not reserve anything.")
    public String getSeatAvailability(
            @ToolParam(description = "Event id from search_activities or a server-provided card in conversation history") String activityId,
            ToolContext toolContext) {

        UUID id = parseUuid(activityId);
        if (id == null) {
            AssistantRequestOutcome.from(toolContext).fail();
            return "Invalid event id.";
        }

        SeatOverview seats;
        Activity activity;
        try {
            activity = activityService.getActivityById(id);
            seats = loadSeatOverview(id);
        } catch (RuntimeException e) {
            AssistantRequestOutcome.from(toolContext).fail();
            return "Event " + activityId + " was not found.";
        }
        Hall hall = hallRepository.findById(activity.getHallId()).orElse(null);
        AssistantCardCollector.from(toolContext).focusEvent(AssistantEventCard.from(activity, hall, false));
        if (seats.totalSeats() == 0) {
            return "This event has no seats configured yet.";
        }

        StringBuilder answer = new StringBuilder();
        answer.append("Event: ").append(activity.getName()).append('\n');
        answer.append("URL: ").append(AssistantEventCard.eventUrl(id)).append('\n');
        answer.append("Unsold seats: ").append(seats.freeSeats()).append(" of ").append(seats.totalSeats()).append('\n');
        answer.append("Temporary reservations are not checked. Cannot confirm live availability or adjacent seats; "
                + "open the seat map to check.\n");
        answer.append("Ticket types: ").append(formatPrices(seats.priceZones())).append('\n');
        for (RowSeats row : seats.rows().stream().limit(MAX_ROWS).toList()) {
            answer.append("- row ").append(row.number()).append(": ")
                    .append(row.freeSeats()).append(" unsold of ").append(row.totalSeats());
            if (!row.ticketTypes().isEmpty()) {
                answer.append(" (").append(String.join(", ", row.ticketTypes())).append(')');
            }
            answer.append('\n');
        }
        if (seats.rows().size() > MAX_ROWS) {
            answer.append("... ").append(seats.rows().size() - MAX_ROWS).append(" more rows omitted.\n");
        }
        return answer.toString().stripTrailing();
    }

    @Tool(name = "list_cities", description = "Cities that currently have Seatlock events.")
    public String listCities() {
        List<String> cities = activityService.getCities();
        return cities.isEmpty() ? "No cities with events yet." : String.join(", ", cities);
    }

    @Tool(name = "list_categories", description = "Event categories available on Seatlock.")
    public String listCategories() {
        List<String> categories = activityCategoryRepository.findAll().stream()
                .map(ActivityCategory::getName)
                .sorted()
                .toList();
        return categories.isEmpty() ? "No categories yet." : String.join(", ", categories);
    }

    @Tool(name = "get_my_upcoming_orders",
            description = "Orders of the signed-in user for upcoming events, with seats, total price and status. "
                    + "Attaches order cards with website URLs. Shows five by default, at most " + MAX_ORDERS + ". "
                    + "Filters by event city, category and inclusive event date range BEFORE pagination. "
                    + "Month boundaries accept yyyy-MM and expand to the whole month. Requires a signed-in user.")
    public String getMyUpcomingOrders(
            @ToolParam(required = false, description = "Event city, exact name from list_cities (case-insensitive)") String city,
            @ToolParam(required = false, description = "Event category, exact name from list_categories (case-insensitive)") String category,
            @ToolParam(required = false, description = "Inclusive first event date yyyy-MM-dd, or first month yyyy-MM. "
                    + "A single month selects its entire calendar month.") String dateFrom,
            @ToolParam(required = false, description = "Inclusive last event date yyyy-MM-dd, or last month yyyy-MM. "
                    + "For two months use first month in dateFrom and last month in dateTo, including all intervening dates.") String dateTo,
            @ToolParam(required = false, description = "Number of orders to show, default 5, maximum 8. "
                    + "Only increase above 5 if the user explicitly asks for more orders.") Integer limit,
            @ToolParam(required = false, description = "Number of orders to skip, default 0. "
                    + "For the next page use the next order offset recorded with the previous cards.") Integer offset,
            ToolContext toolContext) {
        return getMyOrders(city, category, dateFrom, dateTo, limit, offset, toolContext, false);
    }

    @Tool(name = "get_my_past_orders",
            description = "Orders of the signed-in user for past events, with seats, total price and status. "
                    + "Attaches order cards with website URLs. Shows five by default, at most " + MAX_ORDERS + ". "
                    + "Filters by event city, category and inclusive event date range BEFORE pagination. "
                    + "Month boundaries accept yyyy-MM and expand to the whole month. Returns newest past events first. Orders are purchase history, not proof of attendance. Requires a signed-in user.")
    public String getMyPastOrders(
            @ToolParam(required = false, description = "Event city, exact name from list_cities (case-insensitive)") String city,
            @ToolParam(required = false, description = "Event category, exact name from list_categories (case-insensitive)") String category,
            @ToolParam(required = false, description = "Inclusive first event date yyyy-MM-dd, or first month yyyy-MM. "
                    + "A single month selects its entire calendar month.") String dateFrom,
            @ToolParam(required = false, description = "Inclusive last event date yyyy-MM-dd, or last month yyyy-MM. "
                    + "For two months use first month in dateFrom and last month in dateTo, including all intervening dates.") String dateTo,
            @ToolParam(required = false, description = "Number of orders to show, default 5, maximum 8. "
                    + "Only increase above 5 if the user explicitly asks for more orders.") Integer limit,
            @ToolParam(required = false, description = "Number of orders to skip, default 0. "
                    + "For the next page use the next order offset recorded with the previous cards.") Integer offset,
            ToolContext toolContext) {
        return getMyOrders(city, category, dateFrom, dateTo, limit, offset, toolContext, true);
    }

    private String getMyOrders(String city, String category, String dateFrom, String dateTo,
                               Integer limit, Integer offset, ToolContext toolContext, boolean past) {
        UUID userId = currentUserId();
        if (userId == null) {
            AssistantRequestOutcome.from(toolContext).requireAuthentication();
            return NOT_SIGNED_IN;
        }

        AssistantCardCollector cards = AssistantCardCollector.from(toolContext);
        int shownLimit = cards.limit(limit);
        int skipped = offset == null ? 0 : Math.max(0, offset);
        cards.showOrders(List.of(), false, skipped);
        OrderSearchFilter filter;
        try {
            filter = OrderSearchFilter.parse(city, category, dateFrom, dateTo);
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            AssistantRequestOutcome.from(toolContext).fail();
            return "Invalid date range. Use yyyy-MM-dd or yyyy-MM; dateFrom must not be after dateTo.";
        }
        cards.orderSearchContext(filter, past);
        List<Order> orders;
        if (past) {
            orders = filter.isEmpty() ? orderService.getPastOrdersByUserId(userId)
                    : orderService.getPastOrdersByUserId(userId, filter);
        } else {
            orders = filter.isEmpty() ? orderService.getUpcomingOrdersByUserId(userId)
                    : orderService.getUpcomingOrdersByUserId(userId, filter);
        }
        String period = past ? "past" : "upcoming";
        if (orders.isEmpty()) {
            cards.preserveAccompanyingFacts();
            return "The user has no " + period + " orders matching these filters.";
        }

        List<Order> shown = orders.stream().skip(skipped).limit(shownLimit).toList();
        if (shown.isEmpty()) {
            cards.preserveAccompanyingFacts();
            return "No more orders after offset " + skipped + ". Total " + period + " orders: " + orders.size() + '.';
        }
        List<AssistantOrderCard> orderCards = new ArrayList<>();
        StringBuilder answer = new StringBuilder();
        for (Order order : shown) {
            OrderResponse detail = orderService.getOrderByIdForUser(order.getId(), userId);
            orderCards.add(AssistantOrderCard.from(detail));
            String seats = detail.tickets().stream()
                    .map(ticket -> "row " + ticket.rowNumber() + " seat " + ticket.seatNumber())
                    .collect(Collectors.joining(", "));
            Hall hall = detail.activity().hall();
            answer.append("- order ").append(detail.id())
                    .append(" | ").append(detail.activity().name())
                    .append(" | ").append(detail.activity().date())
                    .append(' ').append(detail.activity().startTime())
                    .append(hall != null ? " | " + hall.getName() + ", " + hall.getCity() : "")
                    .append(" | ").append(seats)
                    .append(" | total ").append(formatPrice(detail.totalPrice()))
                    .append(" | status ").append(detail.status())
                    .append(" | url=/my-orders/").append(detail.id())
                    .append('\n');
        }
        cards.showOrders(orderCards, orders.size() > (long) skipped + shown.size(), skipped + shown.size());
        if (orders.size() > (long) skipped + shown.size()) {
            answer.append("... ").append(orders.size() - skipped - shown.size()).append(" more orders omitted.\n");
        }
        return answer.toString().stripTrailing();
    }

    @Tool(name = "get_my_favorite_activities",
            description = "Events the signed-in user marked as favourite, with event cards and website URLs. "
                    + "Shows five by default, at most " + MAX_FAVORITES + ". Requires a signed-in user.")
    public String getMyFavoriteActivities(
            @ToolParam(required = false, description = "Number of events to show, default 5, maximum 8. "
                    + "Only increase above 5 if the user explicitly asks for more events.")
            Integer limit,
            @ToolParam(required = false, description = "Number of favourites to skip, default 0. "
                    + "For the next page use the next offset recorded with the previous cards.")
            Integer offset,
            ToolContext toolContext) {
        UUID userId = currentUserId();
        if (userId == null) {
            AssistantRequestOutcome.from(toolContext).requireAuthentication();
            return NOT_SIGNED_IN;
        }

        List<Activity> favorites = favoriteService.getFavoriteActivities(userId);
        AssistantCardCollector cards = AssistantCardCollector.from(toolContext);
        int shownLimit = cards.limit(limit);
        int skipped = offset == null ? 0 : Math.max(0, offset);
        cards.favoritesContext();
        if (favorites.isEmpty()) {
            cards.showEvents(List.of(), false);
            return "The user has no favourite events yet.";
        }

        List<Activity> shown = favorites.stream()
                .sorted(Comparator.comparing(Activity::getDate).thenComparing(Activity::getStartTime)
                        .thenComparing(Activity::getId))
                .skip(skipped).limit(shownLimit).toList();
        Map<UUID, Hall> halls = hallsById(shown);
        cards.showEvents(shown.stream()
                .map(activity -> AssistantEventCard.from(activity, halls.get(activity.getHallId()), false))
                .toList(), favorites.size() > (long) skipped + shown.size(), skipped + shown.size());
        if (shown.isEmpty()) {
            return "No more favourites after offset " + skipped + ". Total favourites: " + favorites.size() + '.';
        }
        StringBuilder answer = new StringBuilder();
        for (Activity activity : shown) {
            answer.append("- ")
                    .append(formatActivity(activity, halls.get(activity.getHallId()), null))
                    .append('\n');
        }
        if (favorites.size() > (long) skipped + shown.size()) {
            answer.append("... ").append(favorites.size() - skipped - shown.size()).append(" more events omitted.\n");
        }
        return answer.toString().stripTrailing();
    }

    private SeatOverview loadSeatOverview(UUID activityId) {
        SeatMapResponse seatMap = activityService.getSeatMap(activityId);
        Set<UUID> soldSeats = new HashSet<>(ticketRepository.findPurchasedSeatIdsByActivityId(activityId));

        List<RowSeats> rows = new ArrayList<>();
        int freeSeats = 0;
        int totalSeats = 0;
        for (SeatMapRow row : seatMap.rows()) {
            int freeInRow = 0;
            for (SeatMapTicket ticket : row.tickets()) {
                if (!soldSeats.contains(ticket.id())) {
                    freeInRow++;
                }
            }
            freeSeats += freeInRow;
            totalSeats += row.tickets().size();
            rows.add(new RowSeats(row.number(), freeInRow, row.tickets().size(), ticketTypes(row)));
        }
        rows.sort(Comparator.comparingInt(RowSeats::number));
        return new SeatOverview(seatMap.priceZones(), rows, freeSeats, totalSeats);
    }

    private String formatActivity(Activity activity, Hall hall, ActivityCategory category) {
        StringBuilder line = new StringBuilder();
        line.append("id=").append(activity.getId())
                .append(" | ").append(activity.getName())
                .append(" | ").append(activity.getDate())
                .append(' ').append(formatTime(activity.getStartTime()))
                .append('-').append(formatTime(activity.getEndTime()));
        if (hall != null) {
            line.append(" | ").append(hall.getCity()).append(", ").append(hall.getName());
        }
        if (category != null) {
            line.append(" | category: ").append(category.getName());
        }
        line.append(" | url=").append(AssistantEventCard.eventUrl(activity.getId()));
        return line.toString();
    }

    private String formatPrices(List<PriceZoneInfo> priceZones) {
        if (priceZones == null || priceZones.isEmpty()) {
            return "no prices configured";
        }
        return priceZones.stream()
                .map(zone -> zone.type() + " " + formatPrice(zone.price()))
                .collect(Collectors.joining(", "));
    }

    private String formatPrice(Double price) {
        if (price == null) {
            return "unknown";
        }
        return BigDecimal.valueOf(price).stripTrailingZeros().toPlainString();
    }

    private String formatTime(LocalTime time) {
        return time == null ? "?" : time.format(TIME_FORMAT);
    }

    private List<String> ticketTypes(SeatMapRow row) {
        return row.tickets().stream()
                .map(ticket -> ticket.type().name())
                .distinct()
                .sorted()
                .toList();
    }

    private Map<UUID, Hall> hallsById(List<Activity> activities) {
        List<UUID> ids = activities.stream()
                .map(Activity::getHallId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return hallRepository.findAllByIds(ids).stream()
                .collect(Collectors.toMap(Hall::getId, hall -> hall));
    }

    private Map<UUID, ActivityCategory> categoriesById(List<Activity> activities) {
        List<UUID> ids = activities.stream()
                .map(Activity::getActivityCategoryId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return activityCategoryRepository.findAllByIds(ids).stream()
                .collect(Collectors.toMap(ActivityCategory::getId, category -> category));
    }

    private UUID currentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof SeatlockUserDetails details) {
            return details.getId();
        }
        return null;
    }

    private UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private LocalDate parseDate(String value) {
        return value == null || value.isBlank() ? null : LocalDate.parse(value.trim());
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private record RowSeats(int number, int freeSeats, int totalSeats, List<String> ticketTypes) {
    }

    private record SeatOverview(List<PriceZoneInfo> priceZones, List<RowSeats> rows, int freeSeats, int totalSeats) {
    }
}
