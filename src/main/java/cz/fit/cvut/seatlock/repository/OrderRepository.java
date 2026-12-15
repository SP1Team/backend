package cz.fit.cvut.seatlock.repository;

import cz.fit.cvut.seatlock.domain.Hall;
import cz.fit.cvut.seatlock.domain.Order;
import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.dto.OrderActivityResponse;
import cz.fit.cvut.seatlock.dto.OrderResponse;
import cz.fit.cvut.seatlock.dto.OrderSearchFilter;
import cz.fit.cvut.seatlock.dto.OrderTicketResponse;
import static cz.fit.cvut.seatlock.generated.Tables.*;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.Record;
import cz.fit.cvut.seatlock.domain.enums.OrderHistorySection;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.Objects;

@Repository
@RequiredArgsConstructor
public class OrderRepository {

    private final DSLContext dsl;

    public List<Order> findAll() {
        return dsl.selectFrom(APP_ORDER)
                .fetchInto(Order.class);
    }

    public Optional<Order> findById(UUID id) {
        return dsl.selectFrom(APP_ORDER)
                .where(APP_ORDER.ID.eq(id))
                .fetchOptional(r -> {
                    Order o = r.into(Order.class);
                    User user = new User();
                    user.setId(r.get(APP_ORDER.USER_ID));
                    o.setUser(user);
                    return o;
                });
    }

    public Order save(Order order) {
        var record = dsl.newRecord(APP_ORDER, order);
        if (order.getStatus() != null) {
            record.setStatus(order.getStatus().name());
        }
        if (order.getUser() != null) {
            record.setUserId(order.getUser().getId());
        }
        if (order.getId() == null) {
            record.setId(UUID.randomUUID());
            record.insert();
        } else {
            record.update();
        }
        return record.into(Order.class);
    }

    public List<Order> findByUserId(UUID userId) {
        Objects.requireNonNull(userId, "userId");
        var summary = summary();
        return dsl.select(APP_ORDER.fields()).select(summary.fields())
                .from(APP_ORDER)
                .where(APP_ORDER.USER_ID.eq(userId))
                .orderBy(APP_ORDER.CREATED_AT.desc())
                .fetch(this::mapOrder);
    }

    public List<Order> findUpcomingByUserId(UUID userId) {
        return findUpcomingByUserId(userId, new OrderSearchFilter(null, null, null, null));
    }

    public List<Order> findUpcomingByUserId(UUID userId, OrderSearchFilter filter) {
        return findByUserAndPeriod(userId, filter, false);
    }

    private List<Order> findByUserAndPeriod(UUID userId, OrderSearchFilter filter, boolean past) {
        Objects.requireNonNull(userId, "userId");
        var summary = summary();
        Condition condition = APP_ORDER.USER_ID.eq(userId)
                .and(summary.historySection().eq(past ? "PAST" : "UPCOMING"));
        if (filter.city() != null) condition = condition.and(HALL.CITY.equalIgnoreCase(filter.city()));
        if (filter.category() != null) condition = condition.and(ACTIVITY_CATEGORY.NAME.equalIgnoreCase(filter.category()));
        if (filter.dateFrom() != null) condition = condition.and(ACTIVITY.DATE.greaterOrEqual(filter.dateFrom()));
        if (filter.dateTo() != null) condition = condition.and(ACTIVITY.DATE.lessOrEqual(filter.dateTo()));
        return dsl.select(APP_ORDER.fields()).select(summary.fields())
                .from(APP_ORDER)
                .join(TICKET).on(belongsToOrder(TICKET))
                .join(OFFER).on(TICKET.OFFER_ID.eq(OFFER.ID))
                .join(ACTIVITY).on(OFFER.ACTIVITY_ID.eq(ACTIVITY.ID))
                .join(HALL).on(ACTIVITY.HALL_ID.eq(HALL.ID))
                .join(ACTIVITY_CATEGORY).on(ACTIVITY.ACTIVITY_CATEGORY_ID.eq(ACTIVITY_CATEGORY.ID))
                .where(condition)
                .groupBy(APP_ORDER.fields())
                .orderBy(past ? DSL.max(ACTIVITY.DATE).desc() : DSL.min(ACTIVITY.DATE).asc(),
                        past ? DSL.max(ACTIVITY.START_TIME).desc() : DSL.min(ACTIVITY.START_TIME).asc(), APP_ORDER.ID.asc())
                .fetch(this::mapOrder);
    }

    private Order mapOrder(Record record) {
        Order order = record.into(Order.class);
        User user = new User();
        user.setId(record.get(APP_ORDER.USER_ID));
        order.setUser(user);
        order.setHistorySection(OrderHistorySection.valueOf(record.get("history_section", String.class)));
        order.setTotalTicketCount(record.get("total_ticket_count", Integer.class));
        order.setOwnedTicketCount(record.get("owned_ticket_count", Integer.class));
        order.setTransferredTicketCount(record.get("transferred_ticket_count", Integer.class));
        return order;
    }

    /** Ticket membership is immutable history; only ticket.order_id grants ownership in this order. */
    private Condition belongsToOrder(cz.fit.cvut.seatlock.generated.tables.Ticket ticket) {
        return ticket.ORDER_ID.eq(APP_ORDER.ID).or(DSL.exists(DSL.selectOne().from(DSL.table("order_ticket_history"))
                .where(DSL.field("order_id", UUID.class).eq(APP_ORDER.ID))
                .and(DSL.field("ticket_id", UUID.class).eq(ticket.ID))));
    }

    private record Summary(Field<Integer> total, Field<Integer> owned, Field<Integer> transferred,
                           Field<String> historySection) {
        Field<?>[] fields() {
            return new Field<?>[]{total.as("total_ticket_count"), owned.as("owned_ticket_count"),
                    transferred.as("transferred_ticket_count"), historySection.as("history_section")};
        }
    }

    private Summary summary() {
        var ticket = TICKET.as("order_membership");
        var offer = OFFER.as("order_offer");
        var activity = ACTIVITY.as("order_activity");
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Europe/Prague"));
        Field<Integer> total = DSL.selectCount().from(ticket).where(belongsToOrder(ticket)).asField();
        Field<Integer> owned = DSL.selectCount().from(ticket).where(ticket.ORDER_ID.eq(APP_ORDER.ID)).asField();
        var events = ticket.leftJoin(offer).on(ticket.OFFER_ID.eq(offer.ID))
                .leftJoin(activity).on(offer.ACTIVITY_ID.eq(activity.ID));
        Condition upcoming = DSL.exists(DSL.selectOne().from(events)
                .where(ticket.ORDER_ID.eq(APP_ORDER.ID)).and(activity.DATE.greaterOrEqual(today)));
        Condition unknownOwnedDate = DSL.exists(DSL.selectOne().from(events)
                .where(ticket.ORDER_ID.eq(APP_ORDER.ID)).and(activity.DATE.isNull()));
        Condition dated = DSL.exists(DSL.selectOne().from(events)
                .where(belongsToOrder(ticket)).and(activity.DATE.isNotNull()));
        Field<String> section = DSL.when(upcoming, "UPCOMING").when(unknownOwnedDate, "UNDATED")
                .when(dated, "PAST").otherwise("UNDATED");
        return new Summary(total, owned, total.sub(owned), section);
    }

    public List<Order> findPastByUserId(UUID userId) {
        return findPastByUserId(userId, new OrderSearchFilter(null, null, null, null));
    }

    public List<Order> findPastByUserId(UUID userId, OrderSearchFilter filter) {
        return findByUserAndPeriod(userId, filter, true);
    }

    public Optional<OrderResponse> findByIdAsResponse(UUID orderId) {
        return findByIdAsResponse(orderId, DSL.noCondition());
    }

    public Optional<OrderResponse> findByIdAsResponseForUser(UUID orderId, UUID userId) {
        Objects.requireNonNull(userId, "userId");
        return findByIdAsResponse(orderId, APP_ORDER.USER_ID.eq(userId));
    }

    private Optional<OrderResponse> findByIdAsResponse(UUID orderId, Condition access) {
        var summary = summary();
        var rows = dsl.select(
                        APP_ORDER.ID,
                        APP_ORDER.TOTAL_PRICE,
                        APP_ORDER.STATUS,
                        APP_ORDER.CREATED_AT,
                        TICKET.ID.as("ticket_id"),
                        TICKET.ORDER_ID.ne(APP_ORDER.ID).as("transferred"),
                        SEAT.SEAT_NUMBER,
                        SEAT.ROW_NUMBER,
                        ACTIVITY.NAME.as("act_name"),
                        ACTIVITY.DATE.as("act_date"),
                        ACTIVITY.START_TIME,
                        ACTIVITY.END_TIME,
                        ACTIVITY.DESCRIPTION,
                        HALL.ID.as("hall_id"),
                        HALL.NAME.as("hall_name"),
                        HALL.ADDRESS,
                        HALL.CITY
                ).select(summary.fields())
                .from(APP_ORDER)
                .join(TICKET).on(belongsToOrder(TICKET))
                .join(SEAT).on(TICKET.SEAT_ID.eq(SEAT.ID))
                .join(OFFER).on(TICKET.OFFER_ID.eq(OFFER.ID))
                .join(ACTIVITY).on(OFFER.ACTIVITY_ID.eq(ACTIVITY.ID))
                .join(HALL).on(ACTIVITY.HALL_ID.eq(HALL.ID))
                .where(APP_ORDER.ID.eq(orderId))
                .and(access)
                .fetch();

        if (rows.isEmpty()) return Optional.empty();

        var first = rows.get(0);

        Hall hall = new Hall();
        hall.setId(first.get("hall_id", UUID.class));
        hall.setName(first.get("hall_name", String.class));
        hall.setAddress(first.get(HALL.ADDRESS));
        hall.setCity(first.get(HALL.CITY));

        OrderActivityResponse activity = new OrderActivityResponse(
                first.get("act_name", String.class),
                first.get("act_date", LocalDate.class).toString(),
                first.get(ACTIVITY.START_TIME).toString(),
                first.get(ACTIVITY.END_TIME).toString(),
                first.get(ACTIVITY.DESCRIPTION),
                hall
        );

        List<OrderTicketResponse> tickets = rows.stream()
                .map(r -> new OrderTicketResponse(
                        r.get("ticket_id", UUID.class),
                        r.get(SEAT.SEAT_NUMBER),
                        r.get(SEAT.ROW_NUMBER),
                        r.get("transferred",Boolean.class)
                ))
                .toList();

        return Optional.of(new OrderResponse(
                first.get(APP_ORDER.ID),
                first.get(APP_ORDER.TOTAL_PRICE).doubleValue(),
                first.get(APP_ORDER.STATUS),
                first.get(APP_ORDER.CREATED_AT).toString(),
                tickets,
                activity,
                first.get(APP_ORDER.TOTAL_PRICE).toPlainString(),
                OrderHistorySection.valueOf(first.get("history_section", String.class)),
                first.get("total_ticket_count", Integer.class),
                first.get("owned_ticket_count", Integer.class),
                first.get("transferred_ticket_count", Integer.class)
        ));
    }

    public void delete(Order order) {
        dsl.deleteFrom(APP_ORDER)
                .where(APP_ORDER.ID.eq(order.getId()))
                .execute();
    }
}
