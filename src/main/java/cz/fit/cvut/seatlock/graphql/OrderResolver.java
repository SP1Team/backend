package cz.fit.cvut.seatlock.graphql;

import cz.fit.cvut.seatlock.domain.Order;
import cz.fit.cvut.seatlock.dto.CheckoutResponse;
import cz.fit.cvut.seatlock.dto.OrderResponse;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import cz.fit.cvut.seatlock.service.OrderService;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;
import org.springframework.validation.annotation.Validated;

import java.util.List;
import java.util.UUID;

@Controller
@Validated
@RequiredArgsConstructor
public class OrderResolver {

    private final OrderService orderService;

    private UUID getCurrentUserId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof SeatlockUserDetails details) {
            return details.getId();
        }
        throw new AccessDeniedException("User not authenticated");
    }

    @org.springframework.graphql.data.method.annotation.SchemaMapping(typeName="Order",field="tickets")
    public List<cz.fit.cvut.seatlock.dto.OrderTicketResponse> tickets(Object source) {
        return source instanceof OrderResponse response ? response.tickets()
                : orderService.getOrderByIdForUser(((Order)source).getId(),getCurrentUserId()).tickets();
    }
    @org.springframework.graphql.data.method.annotation.SchemaMapping(typeName="Order",field="activity")
    public cz.fit.cvut.seatlock.dto.OrderActivityResponse activity(Object source) {
        return source instanceof OrderResponse response ? response.activity()
                : orderService.getOrderByIdForUser(((Order)source).getId(),getCurrentUserId()).activity();
    }
    @QueryMapping
    public List<Order> getOrders() {
        return orderService.getOrdersByUserId(getCurrentUserId());
    }

    @QueryMapping
    public List<Order> getUpcomingOrders() {
        return orderService.getUpcomingOrdersByUserId(getCurrentUserId());
    }

    @QueryMapping
    public List<Order> getPastOrders() {
        return orderService.getPastOrdersByUserId(getCurrentUserId());
    }

    @QueryMapping
    public OrderResponse getOrderById(@Argument UUID id) {
        return orderService.getOrderByIdForUser(id, getCurrentUserId());
    }

    @MutationMapping
    public CheckoutResponse checkout(
            @Argument @NotNull(message = "Activity ID must not be null") UUID activityId,
            @Argument @NotEmpty(message = "Seat IDs must not be empty") List<@NotNull UUID> seatIds) {
        return orderService.checkout(getCurrentUserId(), activityId, seatIds);
    }
}
