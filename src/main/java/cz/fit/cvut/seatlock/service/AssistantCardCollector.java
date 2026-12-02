package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.AssistantEventCard;
import cz.fit.cvut.seatlock.dto.AssistantOrderCard;
import cz.fit.cvut.seatlock.dto.AssistantCardReference;
import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import cz.fit.cvut.seatlock.dto.AssistantAction;
import cz.fit.cvut.seatlock.dto.OrderSearchFilter;
import org.springframework.ai.chat.model.ToolContext;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Mutable only within one assistant request; never shared between users or conversations. */
final class AssistantCardCollector {

    static final String CONTEXT_KEY = "seatlock.eventCards";
    static final int DEFAULT_LIMIT = 5;
    static final int MAX_LIMIT = 8;
    private static final Pattern MARKDOWN_LINK = Pattern.compile("\\[([^\\]\\r\\n]+)]\\(([^\\s)]+)\\)");

    private final Map<UUID, AssistantEventCard> cards = new LinkedHashMap<>();
    private final Map<UUID, AssistantOrderCard> orders = new LinkedHashMap<>();
    private int limit = DEFAULT_LIMIT;
    private boolean hasMore;
    private boolean focused;
    private boolean accompanyingFacts;
    private Integer nextOffset;
    private boolean moreOrders;
    private Integer nextOrderOffset;
    private ActivitySearchRequest search;
    private OrderSearchFilter orderFilter;
    private boolean pastOrders;

    synchronized void orderSearchContext(OrderSearchFilter filter, boolean past) {
        orderFilter = filter;
        pastOrders = past;
    }
    private AssistantAction.Type eventListing;

    synchronized void searchContext(ActivitySearchRequest search) {
        this.search = search;
        eventListing = AssistantAction.Type.MORE_EVENTS;
    }

    synchronized void favoritesContext() {
        search = null;
        eventListing = AssistantAction.Type.MORE_FAVORITES;
    }

    synchronized boolean hasSearchContext() {
        return !focused && search != null;
    }

    synchronized List<AssistantActionRegistry.Command> continuations(String language, String question) {
        List<AssistantActionRegistry.Command> commands = new ArrayList<>();
        if (!focused && eventListing != null && nextOffset != null
                && (hasMore || cards.size() > cards().size())) {
            commands.add(new AssistantActionRegistry.Command(eventListing, null, search,
                    nextOffset - cards.size() + cards().size(), limit, question, language));
        }
        if (nextOrderOffset != null && (moreOrders || orders.size() > orderCards().size())) {
            commands.add(new AssistantActionRegistry.Command(AssistantAction.Type.MORE_ORDERS, null, null,
                    nextOrderOffset - orders.size() + orderCards().size(), limit, question, language, orderFilter, pastOrders));
        }
        return List.copyOf(commands);
    }

    static AssistantCardCollector from(ToolContext context) {
        return (AssistantCardCollector) context.getContext().get(CONTEXT_KEY);
    }

    synchronized int limit(Integer requested) {
        if (requested != null) {
            limit = Math.max(1, Math.min(requested, MAX_LIMIT));
        }
        return limit;
    }

    synchronized void showEvents(List<AssistantEventCard> events, boolean moreAvailable) {
        showEvents(events, moreAvailable, null);
    }

    synchronized void showEvents(List<AssistantEventCard> events, boolean moreAvailable, Integer nextOffset) {
        cards.clear();
        events.forEach(card -> cards.put(card.eventId(), card));
        hasMore = moreAvailable;
        focused = false;
        this.nextOffset = nextOffset;
    }

    synchronized void focusEvent(AssistantEventCard event) {
        // A lookup first searches for an ID, then fetches details. Show the requested details,
        // rather than unrelated search hits used to discover that ID.
        if (!focused) {
            cards.clear();
            hasMore = false;
            focused = true;
            nextOffset = null;
        }
        AssistantEventCard previous = cards.get(event.eventId());
        if (previous == null || event.description() != null || previous.description() == null) {
            cards.put(event.eventId(), event);
        }
    }

    synchronized List<AssistantEventCard> cards() {
        return cards.values().stream().limit(eventBudget()).toList();
    }

    synchronized void showOrders(List<AssistantOrderCard> orderCards, boolean moreAvailable, int nextOffset) {
        orders.clear();
        orderCards.forEach(card -> orders.put(card.orderId(), card));
        moreOrders = moreAvailable;
        nextOrderOffset = nextOffset;
    }

    synchronized List<AssistantOrderCard> orderCards() {
        return orders.values().stream().limit(limit - eventBudget()).toList();
    }

    synchronized List<AssistantCardReference> references() {
        List<AssistantCardReference> visible = new ArrayList<>();
        visible.addAll(cards());
        visible.addAll(orderCards());
        return List.copyOf(visible);
    }

    synchronized List<AssistantCardReference> listingReferences() {
        List<AssistantCardReference> collected = new ArrayList<>();
        collected.addAll(cards.values());
        collected.addAll(orders.values());
        return List.copyOf(collected);
    }

    private int eventBudget() {
        // Reserve room for both kinds in a mixed answer, sharing a single response limit.
        int orderBudget = Math.min(orders.size(), limit / 2);
        int eventBudget = Math.min(cards.size(), limit - orderBudget);
        orderBudget = Math.min(orders.size(), limit - eventBudget);
        return Math.min(cards.size(), limit - orderBudget);
    }

    synchronized void preserveAccompanyingFacts() {
        accompanyingFacts = true;
    }

    synchronized boolean isListing() {
        return !focused && !accompanyingFacts && (!cards.isEmpty() || !orders.isEmpty());
    }

    synchronized boolean hasMore() {
        return hasMore || moreOrders || cards.size() + orders.size() > limit;
    }

    synchronized String normalizeEventLinks(String answer) {
        if (cards.isEmpty() && orders.isEmpty()) {
            return answer;
        }
        return MARKDOWN_LINK.matcher(answer).replaceAll(match -> {
            for (AssistantCardReference card : references()) {
                if (match.group(2).contains(card.referenceId().toString())) {
                    return Matcher.quoteReplacement("[" + match.group(1) + "](" + card.url() + ")");
                }
            }
            // Keep the label, but do not publish a model-generated destination absent from the cards.
            return Matcher.quoteReplacement(match.group(1));
        });
    }

    synchronized String memorySummary() {
        if (cards.isEmpty() && orders.isEmpty()) {
            return "";
        }
        StringBuilder summary = new StringBuilder("\n\nServer-provided cards shown to the user:\nEvent cards, in order:\n");
        int index = 1;
        for (AssistantEventCard card : cards()) {
            summary.append(index++).append(". id=").append(card.eventId()).append(" | ")
                    .append(card.name()).append(" | ").append(card.date())
                    .append(" | ").append(card.url()).append('\n');
        }
        if ((hasMore || cards.size() > cards().size()) && nextOffset != null) {
            summary.append("More matching events exist. For the next event page use offset=")
                    .append(nextOffset - cards.size() + cards().size()).append('.');
        }
        summary.append("\nOrder cards, in order:\n");
        if (orderFilter != null) {
            summary.append("Order period=").append(pastOrders ? "past" : "upcoming")
                    .append(". Order filters: city=").append(orderFilter.city()).append("; category=")
                    .append(orderFilter.category()).append("; dateFrom=").append(orderFilter.dateFrom())
                    .append("; dateTo=").append(orderFilter.dateTo()).append(". Preserve these for the next order page.\n");
        }
        index = 1;
        for (AssistantOrderCard card : orderCards()) {
            summary.append(index++).append(". orderId=").append(card.orderId()).append(" | ")
                    .append(card.name()).append(" | ").append(card.date()).append(" | ")
                    .append(card.orderStatus()).append(" | total ").append(card.totalPrice())
                    .append(" | seats: ").append(card.seats().stream()
                            .map(seat -> "row " + seat.rowNumber() + " seat " + seat.seatNumber())
                            .collect(java.util.stream.Collectors.joining(", ")))
                    .append(" | ").append(card.url()).append('\n');
        }
        if ((moreOrders || orders.size() > orderCards().size()) && nextOrderOffset != null) {
            summary.append("More orders exist. For the next order page use offset=")
                    .append(nextOrderOffset - orders.size() + orderCards().size()).append('.');
        }
        return summary.toString();
    }
}
