package cz.fit.cvut.seatlock.graphql;

import cz.fit.cvut.seatlock.config.GraphQlConfig;
import cz.fit.cvut.seatlock.dto.OrderResponse;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import cz.fit.cvut.seatlock.service.OrderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.GraphQlTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@GraphQlTest(OrderResolver.class)
@Import({GraphQlConfig.class, GlobalGraphQLExceptionHandler.class})
class OrderAccessGraphQlTest {

    private static final String DOCUMENT = """
            query($id: ID!) { getOrderById(id: $id) { id totalPrice status } }
            """;

    @Autowired
    private GraphQlTester graphQlTester;

    @MockitoBean
    private OrderService orderService;

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void anonymousVisitorCannotReadOrderDetails() {
        SecurityContextHolder.clearContext();
        graphQlTester.document(DOCUMENT).variable("id", UUID.randomUUID().toString()).execute()
                .errors().satisfy(errors -> assertThat(errors).isNotEmpty().allSatisfy(error ->
                        assertThat(error.getErrorType()).isEqualTo(ErrorType.FORBIDDEN)));

        verifyNoInteractions(orderService);
    }

    @Test
    void orderPageReadsDetailsOnlyForTheSignedInUser() {
        UUID userId = signIn();
        UUID orderId = UUID.randomUUID();
        when(orderService.getOrderByIdForUser(orderId, userId))
                .thenReturn(new OrderResponse(orderId, 1200.0, "PAID", "2030-01-01T12:00:00", List.of(), null));

        graphQlTester.document(DOCUMENT).variable("id", orderId.toString()).execute().errors().verify()
                .path("getOrderById.id").entity(String.class).isEqualTo(orderId.toString());

        verify(orderService).getOrderByIdForUser(orderId, userId);
        verify(orderService, never()).getOrderById(any());
    }

    @Test
    void anotherUsersOrderIsNotReturned() {
        UUID userId = signIn();
        UUID inaccessibleOrder = UUID.randomUUID();
        when(orderService.getOrderByIdForUser(inaccessibleOrder, userId))
                .thenThrow(new RuntimeException("Order not found"));

        graphQlTester.document(DOCUMENT).variable("id", inaccessibleOrder.toString()).execute()
                .errors().satisfy(errors -> assertThat(errors).isNotEmpty())
                .path("getOrderById").valueIsNull();

        verify(orderService).getOrderByIdForUser(inaccessibleOrder, userId);
        verify(orderService, never()).getOrderById(any());
    }

    @Test
    void bannedAccountStillReadsItsOwnOrderButCheckoutHasMachineReadableDenial() {
        UUID userId=UUID.randomUUID();UUID orderId=UUID.randomUUID();
        var principal=new SeatlockUserDetails(userId,"banned@example.invalid","unused",List.of(),true);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,List.of()));
        when(orderService.getOrderByIdForUser(orderId,userId)).thenReturn(new OrderResponse(orderId,10.0,"PAID","2030-01-01T12:00:00",List.of(),null));
        graphQlTester.document(DOCUMENT).variable("id",orderId.toString()).execute().errors().verify()
                .path("getOrderById.id").entity(String.class).isEqualTo(orderId.toString());
        when(orderService.checkout(any(),any(),any())).thenThrow(new cz.fit.cvut.seatlock.exception.AccountBannedException());
        graphQlTester.document("mutation($activity:ID!,$seat:ID!){checkout(activityId:$activity,seatIds:[$seat]){activityId}}")
                .variable("activity",UUID.randomUUID().toString()).variable("seat",UUID.randomUUID().toString()).execute()
                .errors().satisfy(errors->assertThat(errors).hasSize(1).allSatisfy(error->{
                    assertThat(error.getExtensions()).containsEntry("code","ACCOUNT_BANNED");
                    assertThat(error.getErrorType()).isEqualTo(ErrorType.FORBIDDEN);
                    assertThat(error.getMessage()).isEqualTo("Account is banned");
                }));
    }

    @Test
    void pendingUnbanCheckoutIsRetryableAndDoesNotReportABan() {
        signIn();
        when(orderService.checkout(any(),any(),any())).thenThrow(new cz.fit.cvut.seatlock.exception.RestrictionSyncPendingException());
        graphQlTester.document("mutation($activity:ID!,$seat:ID!){checkout(activityId:$activity,seatIds:[$seat]){activityId}}")
                .variable("activity",UUID.randomUUID().toString()).variable("seat",UUID.randomUUID().toString()).execute()
                .errors().satisfy(errors->assertThat(errors).hasSize(1).allSatisfy(error->
                        assertThat(error.getExtensions()).containsEntry("code","RESTRICTION_CHECK_UNAVAILABLE")));
    }

    @Test
    void ownershipSummaryIsAvailableOnAllOrderListsAndDetails() {
        UUID userId = signIn();
        UUID orderId = UUID.randomUUID();
        var order = new cz.fit.cvut.seatlock.domain.Order();
        order.setId(orderId);
        order.setHistorySection(cz.fit.cvut.seatlock.domain.enums.OrderHistorySection.PAST);
        order.setTotalTicketCount(2);
        order.setOwnedTicketCount(0);
        order.setTransferredTicketCount(2);
        when(orderService.getOrdersByUserId(userId)).thenReturn(List.of(order));
        when(orderService.getUpcomingOrdersByUserId(userId)).thenReturn(List.of());
        when(orderService.getPastOrdersByUserId(userId)).thenReturn(List.of(order));
        when(orderService.getOrderByIdForUser(orderId, userId)).thenReturn(new OrderResponse(
                orderId, 1950.0, "PAID", "2030-01-01T12:00:00", List.of(), null, "1950.00",
                cz.fit.cvut.seatlock.domain.enums.OrderHistorySection.PAST, 2, 0, 2));
        graphQlTester.document("""
                query($id: ID!) {
                    getOrders { historySection totalTicketCount ownedTicketCount transferredTicketCount }
                    getUpcomingOrders { id }
                    getPastOrders { historySection ownedTicketCount }
                    getOrderById(id: $id) { historySection totalTicketCount ownedTicketCount transferredTicketCount totalPriceExact }
                }
                """).variable("id", orderId.toString()).execute().errors().verify()
                .path("getOrders[0].historySection").entity(String.class).isEqualTo("PAST")
                .path("getOrders[0].totalTicketCount").entity(Integer.class).isEqualTo(2)
                .path("getOrders[0].ownedTicketCount").entity(Integer.class).isEqualTo(0)
                .path("getOrders[0].transferredTicketCount").entity(Integer.class).isEqualTo(2)
                .path("getUpcomingOrders").entityList(Object.class).hasSize(0)
                .path("getPastOrders[0].historySection").entity(String.class).isEqualTo("PAST")
                .path("getOrderById.historySection").entity(String.class).isEqualTo("PAST")
                .path("getOrderById.ownedTicketCount").entity(Integer.class).isEqualTo(0)
                .path("getOrderById.transferredTicketCount").entity(Integer.class).isEqualTo(2)
                .path("getOrderById.totalPriceExact").entity(String.class).isEqualTo("1950.00");
    }

    private UUID signIn() {
        UUID userId = UUID.randomUUID();
        var principal = new SeatlockUserDetails(userId, "test@example.com", "unused", List.of());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return userId;
    }
}
