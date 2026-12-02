package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.Activity;
import cz.fit.cvut.seatlock.domain.Hall;
import cz.fit.cvut.seatlock.domain.Order;
import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.dto.AssistantAnswer;
import cz.fit.cvut.seatlock.dto.AssistantAction;
import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import cz.fit.cvut.seatlock.dto.AssistantEventCard;
import cz.fit.cvut.seatlock.dto.AssistantStatus;
import cz.fit.cvut.seatlock.dto.AssistantOrderCard;
import cz.fit.cvut.seatlock.dto.AssistantOrderSeat;
import cz.fit.cvut.seatlock.dto.OrderResponse;
import cz.fit.cvut.seatlock.dto.OrderActivityResponse;
import cz.fit.cvut.seatlock.dto.OrderTicketResponse;
import com.openai.errors.OpenAIIoException;
import cz.fit.cvut.seatlock.dto.SeatMapResponse;
import cz.fit.cvut.seatlock.repository.ActivityCategoryRepository;
import cz.fit.cvut.seatlock.repository.HallRepository;
import cz.fit.cvut.seatlock.repository.PerformerRepository;
import cz.fit.cvut.seatlock.repository.TicketRepository;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;

class AssistantEventCardsTest {

    private ActivityService activityService;
    private FavoriteService favoriteService;
    private OrderService orderService;
    private HallRepository hallRepository;
    private TicketRepository ticketRepository;
    private AssistantTools tools;
    private Hall hall;
    private List<Activity> events;

    @BeforeEach
    void setUp() {
        activityService = mock(ActivityService.class);
        favoriteService = mock(FavoriteService.class);
        orderService = mock(OrderService.class);
        hallRepository = mock(HallRepository.class);
        ticketRepository = mock(TicketRepository.class);
        tools = new AssistantTools(activityService, orderService, favoriteService,
                ticketRepository, hallRepository, mock(ActivityCategoryRepository.class), mock(PerformerRepository.class));
        hall = new Hall("Ziggo Dome", "De Passage 100", "Amsterdam");
        hall.setId(UUID.randomUUID());
        events = IntStream.rangeClosed(1, 10).mapToObj(number -> {
            Activity event = new Activity();
            event.setId(UUID.randomUUID());
            event.setName("Event " + number);
            event.setDate(LocalDate.of(2026, 5, number));
            event.setStartTime(LocalTime.of(12, 0));
            event.setEndTime(LocalTime.of(14, 0));
            event.setHallId(hall.getId());
            event.setActivityCategoryId(UUID.randomUUID());
            event.setDescription("Event description " + number);
            return event;
        }).toList();
        when(activityService.search(any())).thenReturn(events);
        when(hallRepository.findAllByIds(anyList())).thenReturn(List.of(hall));
        when(hallRepository.findById(hall.getId())).thenReturn(Optional.of(hall));
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void collectsFiveCardsFromToolDataWithLocalTimesAndRealRoutes() {
        AssistantAnswer answer = service(prompt -> callTool(prompt, "search_activities", "{}"))
                .ask("Find events", "conversation", null);

        assertThat(answer.cards()).hasSize(5);
        assertThat(answer.status()).isEqualTo(AssistantStatus.OK);
        assertThat(answer.hasMoreCards()).isTrue();
        AssistantEventCard first = answer.cards().getFirst();
        assertThat(first.type()).isEqualTo("event");
        assertThat(first.eventId()).isEqualTo(events.getFirst().getId());
        assertThat(first.name()).isEqualTo("Event 1");
        assertThat(first.date()).isEqualTo("2026-05-01");
        assertThat(first.startTime()).isEqualTo("12:00");
        assertThat(first.endTime()).isEqualTo("14:00");
        assertThat(first.hallName()).isEqualTo("Ziggo Dome");
        assertThat(first.city()).isEqualTo("Amsterdam");
        assertThat(first.description()).isNull();
        assertThat(first.url()).isEqualTo("/event/" + first.eventId() + "/seatmap");
    }

    @ParameterizedTest
    @ValueSource(ints = {8, 100})
    void neverReturnsMoreThanEightCards(int limit) {
        AssistantAnswer answer = service(prompt -> callTool(prompt, "search_activities", "{\"limit\":" + limit + "}"))
                .ask("Show more", "conversation", null);

        assertThat(answer.cards()).hasSize(8);
        assertThat(answer.hasMoreCards()).isTrue();
    }

    @Test
    void detailsReplaceDiscoveryCardsAndAreNotDuplicatedBySeatLookup() {
        Activity selected = events.get(1);
        when(activityService.getActivityById(selected.getId())).thenReturn(selected);
        when(activityService.getSeatMap(selected.getId())).thenReturn(new SeatMapResponse(List.of(), List.of()));
        String input = "{\"activityId\":\"" + selected.getId() + "\"}";

        AssistantAnswer answer = service(prompt -> {
            callTool(prompt, "search_activities", "{}");
            callTool(prompt, "get_activity_details", input);
            callTool(prompt, "get_seat_availability", input);
        }).ask("Tell me about the second event", "conversation", null);

        assertThat(answer.cards()).hasSize(1);
        assertThat(answer.cards().getFirst().eventId()).isEqualTo(selected.getId());
        assertThat(answer.cards().getFirst().description()).isEqualTo(selected.getDescription());
        assertThat(answer.hasMoreCards()).isFalse();
    }

    @Test
    void noMatchesReturnEmptyCards() {
        when(activityService.search(any())).thenReturn(List.of());
        AssistantAnswer answer = service(prompt -> callTool(prompt, "search_activities", "{}"))
                .ask("Find events", "conversation", null);

        assertThat(answer.cards()).isEmpty();
        assertThat(answer.hasMoreCards()).isFalse();
        assertThat(answer.status()).isEqualTo(AssistantStatus.OK);
    }

    @Test
    void doesNotReturnPersonalCardsToAnonymousVisitors() {
        AssistantAnswer answer = service(prompt -> callTool(prompt, "get_my_favorite_activities", "{}"))
                .ask("My favourites", "conversation", null);

        assertThat(answer.cards()).isEmpty();
        assertThat(answer.status()).isEqualTo(AssistantStatus.AUTH_REQUIRED);
        verifyNoInteractions(favoriteService);
    }

    @Test
    void favoriteCardsComeFromTheAuthenticatedUser() {
        UUID userId = UUID.randomUUID();
        var principal = new SeatlockUserDetails(userId, "test@example.com", "unused", List.of());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        when(favoriteService.getFavoriteActivities(userId)).thenReturn(events);

        AssistantAnswer answer = service(prompt -> callTool(prompt, "get_my_favorite_activities", "{}"))
                .ask("My favourites", "conversation", userId);

        assertThat(answer.cards()).hasSize(5);
        assertThat(answer.hasMoreCards()).isTrue();
        assertThat(answer.status()).isEqualTo(AssistantStatus.OK);
        verify(favoriteService).getFavoriteActivities(userId);
    }

    @Test
    void cardsDoNotCarryOverToTheNextMessage() {
        AtomicInteger calls = new AtomicInteger();
        AssistantService service = service(prompt -> {
            if (calls.getAndIncrement() == 0) {
                callTool(prompt, "search_activities", "{}");
            } else {
                String context = prompt.getInstructions().stream().map(message -> message.getText())
                        .reduce("", (first, second) -> first + second);
                assertThat(context).contains(events.getFirst().getId().toString(), "Event 1", "offset=5");
            }
        });

        assertThat(service.ask("Find events", "conversation", null).cards()).hasSize(5);
        AssistantAnswer next = service.ask("Thanks", "conversation", null);
        assertThat(next.cards()).isEmpty();
        assertThat(next.hasMoreCards()).isFalse();
    }

    @Test
    void nextPageSkipsPreviouslyShownEvents() {
        AssistantAnswer answer = service(prompt -> callTool(prompt, "search_activities", "{\"offset\":5}"))
                .ask("Show the next events", "conversation", null);

        assertThat(answer.cards()).extracting(AssistantEventCard::name)
                .containsExactly("Event 6", "Event 7", "Event 8", "Event 9", "Event 10");
        assertThat(answer.hasMoreCards()).isFalse();
    }

    @Test
    void concurrentUsersHaveSeparateCardCollectors() throws Exception {
        AssistantService service = service(prompt -> {
            String question = prompt.getInstructions().stream().filter(UserMessage.class::isInstance)
                    .map(message -> message.getText()).reduce((first, second) -> second).orElseThrow();
            callTool(prompt, "search_activities", "{\"limit\":" + question + "}");
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> service.ask("2", "shared-id", UUID.randomUUID()));
            var second = pool.submit(() -> service.ask("8", "shared-id", UUID.randomUUID()));
            assertThat(first.get(5, TimeUnit.SECONDS).cards()).hasSize(2);
            assertThat(second.get(5, TimeUnit.SECONDS).cards()).hasSize(8);
        }
    }

    @Test
    void unexpectedFailureDoesNotExposePartiallyCollectedCards() {
        AssistantAnswer answer = service(prompt -> {
            callTool(prompt, "search_activities", "{}");
            throw new IllegalStateException("Simulated provider failure");
        }).ask("Find events", "conversation", null);

        assertThat(answer.answer()).contains("could not get");
        assertThat(answer.cards()).isEmpty();
        assertThat(answer.hasMoreCards()).isFalse();
        assertThat(answer.status()).isEqualTo(AssistantStatus.ERROR);
    }

    @Test
    void duplicateEventsProduceOneCard() {
        when(activityService.search(any())).thenReturn(List.of(events.getFirst(), events.getFirst()));
        AssistantAnswer answer = service(prompt -> callTool(prompt, "search_activities", "{}"))
                .ask("Find events", "conversation", null);

        assertThat(answer.cards()).hasSize(1);
    }

    @Test
    void eventLinksUseServerRoutesAndUnknownDestinationsAreRemoved() {
        UUID knownId = events.getFirst().getId();
        when(activityService.getActivityById(knownId)).thenReturn(events.getFirst());
        when(activityService.getSeatMap(knownId)).thenReturn(new SeatMapResponse(List.of(), List.of()));
        UUID unknownId = UUID.randomUUID();
        String generated = "[Event](/_event/" + knownId + "/seatmap) "
                + "[Unknown](/event/" + unknownId + "/seatmap)";
        AssistantAnswer answer = service(prompt -> {
            callTool(prompt, "search_activities", "{}");
            callTool(prompt, "get_activity_details", "{\"activityId\":\"" + knownId + "\"}");
        }, generated)
                .ask("Find events", "conversation", null);

        assertThat(answer.answer()).isEqualTo("[Event](/event/" + knownId + "/seatmap) Unknown");
    }

    @Test
    void listingTextDoesNotRepeatCardContents() {
        String generated = "Here are five events.\n\n- **Event 1** — 1 May, 12:00, Ziggo Dome\n"
                + "- **Event 2** — 2 May, 12:00, Ziggo Dome\n\nWant more?";
        AssistantAnswer answer = service(prompt -> callTool(prompt, "search_activities", "{}"), generated)
                .ask("Find events", "conversation", null);

        assertThat(answer.answer()).isEqualTo("Here are five events.\n\nWant more?");
        assertThat(answer.cards()).hasSize(5);
        assertThat(answer.status()).isEqualTo(AssistantStatus.OK);
    }

    @Test
    void mixedOrderDetailsAreNotRemovedWithListingText() {
        UUID userId = UUID.randomUUID();
        var principal = new SeatlockUserDetails(userId, "test@example.com", "unused", List.of());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        String generated = "Your order for Event 1 has two seats, row 3.";
        AssistantAnswer answer = service(prompt -> {
            callTool(prompt, "search_activities", "{}");
            callTool(prompt, "get_my_upcoming_orders", "{}");
        }, generated).ask("Find events and show my orders", "conversation", userId);

        assertThat(answer.answer()).isEqualTo(generated);
        assertThat(answer.cards()).hasSize(5);
    }

    @Test
    void authenticationGuidanceIsNeverCompactedAway() {
        String generated = "Sign in to see whether Event 1 is in your favourites.";
        AssistantAnswer answer = service(prompt -> {
            callTool(prompt, "search_activities", "{}");
            callTool(prompt, "get_my_favorite_activities", "{}");
        }, generated).ask("Find events and my favourites", "conversation", null);

        assertThat(answer.answer()).isEqualTo(generated);
        assertThat(answer.status()).isEqualTo(AssistantStatus.AUTH_REQUIRED);
    }

    @Test
    void ordersRequireAuthenticationWithoutReadingPersonalData() {
        AssistantAnswer answer = service(prompt -> callTool(prompt, "get_my_upcoming_orders", "{}"))
                .ask("My orders", "conversation", null);

        assertThat(answer.status()).isEqualTo(AssistantStatus.AUTH_REQUIRED);
        assertThat(answer.cards()).isEmpty();
        verifyNoInteractions(orderService);
    }

    @Test
    void authenticatedUserWithNoOrdersGetsOk() {
        UUID userId = UUID.randomUUID();
        var principal = new SeatlockUserDetails(userId, "test@example.com", "unused", List.of());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        when(orderService.getUpcomingOrdersByUserId(userId)).thenReturn(List.of());

        AssistantAnswer answer = service(prompt -> callTool(prompt, "get_my_upcoming_orders", "{}"))
                .ask("My orders", "conversation", userId);

        assertThat(answer.status()).isEqualTo(AssistantStatus.OK);
        verify(orderService).getUpcomingOrdersByUserId(userId);
    }

    @Test
    void publicCardsRemainVisibleWhenPersonalPartRequiresLogin() {
        AssistantAnswer answer = service(prompt -> {
            callTool(prompt, "search_activities", "{}");
            callTool(prompt, "get_my_favorite_activities", "{}");
        }).ask("Find events and my favourites", "conversation", null);

        assertThat(answer.status()).isEqualTo(AssistantStatus.AUTH_REQUIRED);
        assertThat(answer.cards()).hasSize(5);
        verifyNoInteractions(favoriteService);
    }

    @Test
    void handledSearchFailureIsErrorEvenIfModelReturnsText() {
        when(activityService.search(any())).thenThrow(new IllegalStateException("Search unavailable"));

        AssistantAnswer answer = service(prompt -> callTool(prompt, "search_activities", "{}"))
                .ask("Find events", "conversation", null);

        assertThat(answer.status()).isEqualTo(AssistantStatus.ERROR);
        assertThat(answer.cards()).isEmpty();
    }

    @Test
    void toolErrorTakesPriorityOverAuthenticationRequired() {
        when(activityService.search(any())).thenThrow(new IllegalStateException("Search unavailable"));
        AssistantAnswer answer = service(prompt -> {
            callTool(prompt, "search_activities", "{}");
            callTool(prompt, "get_my_upcoming_orders", "{}");
        }).ask("Events and my orders", "conversation", null);

        assertThat(answer.status()).isEqualTo(AssistantStatus.ERROR);
    }

    @Test
    void authenticationStatusDoesNotCarryOverToNextMessage() {
        AtomicInteger calls = new AtomicInteger();
        AssistantService service = service(prompt -> {
            if (calls.getAndIncrement() == 0) {
                callTool(prompt, "get_my_upcoming_orders", "{}");
            }
        });

        assertThat(service.ask("My orders", "conversation", null).status()).isEqualTo(AssistantStatus.AUTH_REQUIRED);
        assertThat(service.ask("Thanks", "conversation", null).status()).isEqualTo(AssistantStatus.OK);
    }

    @Test
    void statusDoesNotDependOnModelWording() {
        AssistantAnswer answer = service(prompt -> {}, "Please sign in. AI unavailable. Error.")
                .ask("How do I sign in?", "conversation", null);

        assertThat(answer.status()).isEqualTo(AssistantStatus.OK);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void providerNetworkFailuresAreAiUnavailable(boolean wrapped) {
        var providerFailure = mock(OpenAIIoException.class);
        AssistantAnswer answer = service(prompt -> {
            throw wrapped ? new IllegalStateException(providerFailure) : providerFailure;
        }).ask("Find events", "conversation", null);

        assertThat(answer.status()).isEqualTo(AssistantStatus.AI_UNAVAILABLE);
        assertThat(answer.cards()).isEmpty();
        assertThat(answer.hasMoreCards()).isFalse();
    }

    @Test
    void blankModelAnswerIsError() {
        AssistantAnswer answer = service(prompt -> callTool(prompt, "search_activities", "{}"), " ")
                .ask("Find events", "conversation", null);

        assertThat(answer.status()).isEqualTo(AssistantStatus.ERROR);
        assertThat(answer.cards()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"get_activity_details", "get_seat_availability"})
    void invalidEventIdIsError(String tool) {
        AssistantAnswer answer = service(prompt -> callTool(prompt, tool, "{\"activityId\":\"not-a-uuid\"}"))
                .ask("Tell me about an event", "conversation", null);

        assertThat(answer.status()).isEqualTo(AssistantStatus.ERROR);
        verifyNoInteractions(activityService);
    }

    @Test
    void upcomingOrdersBecomeFiveCompactCardsWithoutDuplicateText() {
        UUID userId = signIn();
        List<OrderResponse> details = stubOrders(userId, 10);
        String generated = "Here are your orders.\n\n- **Event 1** — row 3 seats 7, 8, total 1200, PAID";
        AssistantAnswer answer = service(prompt -> callTool(prompt, "get_my_upcoming_orders", "{}"), generated)
                .ask("My tickets", "conversation", userId);

        assertThat(answer.status()).isEqualTo(AssistantStatus.OK);
        assertThat(answer.cards()).isEmpty();
        assertThat(answer.orderCards()).hasSize(5);
        assertThat(answer.hasMoreCards()).isTrue();
        assertThat(answer.answer()).isEqualTo("Here are your orders.");
        AssistantOrderCard first = answer.orderCards().getFirst();
        assertThat(first.type()).isEqualTo("order");
        assertThat(first.orderId()).isEqualTo(details.getFirst().id());
        assertThat(first.name()).isEqualTo("Event 1");
        assertThat(first.date()).isEqualTo("2030-05-01");
        assertThat(first.startTime()).isEqualTo("12:00");
        assertThat(first.endTime()).isEqualTo("14:00");
        assertThat(first.seats()).containsExactly(new AssistantOrderSeat(3, 7), new AssistantOrderSeat(3, 8));
        assertThat(first.totalPrice()).isEqualTo(1200.0);
        assertThat(first.orderStatus()).isEqualTo("PAID");
        assertThat(first.url()).isEqualTo("/my-orders/" + first.orderId());
        verify(orderService, never()).getOrderById(any());
    }

    @ParameterizedTest
    @ValueSource(ints = {8, 100})
    void orderCardsAreCappedAtEight(int limit) {
        UUID userId = signIn();
        stubOrders(userId, 10);
        AssistantAnswer answer = service(prompt -> callTool(prompt, "get_my_upcoming_orders",
                "{\"limit\":" + limit + "}"))
                .ask("More orders", "conversation", userId);

        assertThat(answer.orderCards()).hasSize(8);
        assertThat(answer.hasMoreCards()).isTrue();
    }

    @Test
    void nextOrderPageSkipsAlreadyDisplayedOrders() {
        UUID userId = signIn();
        List<OrderResponse> details = stubOrders(userId, 10);
        AssistantAnswer answer = service(prompt -> callTool(prompt, "get_my_upcoming_orders", "{\"offset\":5}"))
                .ask("Next orders", "conversation", userId);

        assertThat(answer.orderCards()).extracting(AssistantOrderCard::orderId)
                .containsExactlyElementsOf(details.subList(5, 10).stream().map(OrderResponse::id).toList());
        assertThat(answer.hasMoreCards()).isFalse();
    }

    @Test
    void mixedCardsShareOneLimitAndRememberCorrectNextOffsets() {
        UUID userId = signIn();
        stubOrders(userId, 10);
        AtomicInteger calls = new AtomicInteger();
        AssistantService service = service(prompt -> {
            if (calls.getAndIncrement() == 0) {
                callTool(prompt, "search_activities", "{}");
                callTool(prompt, "get_my_upcoming_orders", "{}");
            } else {
                String memory = prompt.getInstructions().stream().map(message -> message.getText())
                        .reduce("", (first, second) -> first + second);
                assertThat(memory).contains("next event page use offset=3", "next order page use offset=2",
                        "row 3 seat 7", "PAID");
            }
        });
        AssistantAnswer answer = service.ask("Events and my orders", "conversation", userId);

        assertThat(answer.cards()).hasSize(3);
        assertThat(answer.orderCards()).hasSize(2);
        assertThat(answer.hasMoreCards()).isTrue();
        AssistantAnswer next = service.ask("Thanks", "conversation", userId);
        assertThat(next.cards()).isEmpty();
        assertThat(next.orderCards()).isEmpty();
    }

    @Test
    void mixedCardTypesNeverExceedEightTogether() {
        UUID userId = signIn();
        stubOrders(userId, 10);
        AssistantAnswer answer = service(prompt -> {
            callTool(prompt, "search_activities", "{\"limit\":8}");
            callTool(prompt, "get_my_upcoming_orders", "{\"limit\":8}");
        }, "Here are your results.\n\n- Event 1\n- Event 5\n- Event 8")
                .ask("Eight cards", "conversation", userId);

        assertThat(answer.cards()).hasSize(4);
        assertThat(answer.orderCards()).hasSize(4);
        assertThat(answer.answer()).isEqualTo("Here are your results.");
    }

    @Test
    void modelCannotChooseAnotherUsersOrders() {
        UUID userId = signIn();
        UUID otherUser = UUID.randomUUID();
        List<OrderResponse> details = stubOrders(userId, 2);
        AssistantAnswer answer = service(prompt -> callTool(prompt, "get_my_upcoming_orders",
                "{\"userId\":\"" + otherUser + "\"}"))
                .ask("Read another account", "conversation", userId);

        assertThat(answer.status()).isEqualTo(AssistantStatus.OK);
        assertThat(answer.orderCards()).hasSize(2);
        verify(orderService).getUpcomingOrdersByUserId(userId);
        verify(orderService, never()).getUpcomingOrdersByUserId(otherUser);
        for (OrderResponse detail : details) {
            verify(orderService).getOrderByIdForUser(detail.id(), userId);
        }
    }

    @Test
    void failedScopedOrderReadReturnsNoPartialPrivateCards() {
        UUID userId = signIn();
        List<OrderResponse> details = stubOrders(userId, 2);
        when(orderService.getOrderByIdForUser(details.get(1).id(), userId))
                .thenThrow(new IllegalStateException("Order not found for this user"));
        AssistantAnswer answer = service(prompt -> callTool(prompt, "get_my_upcoming_orders", "{}"))
                .ask("My orders", "conversation", userId);

        assertThat(answer.status()).isEqualTo(AssistantStatus.ERROR);
        assertThat(answer.orderCards()).isEmpty();
        assertThat(answer.cards()).isEmpty();
    }

    @Test
    void distinctOrdersForOneEventAreNotMerged() {
        UUID userId = signIn();
        List<OrderResponse> details = stubOrders(userId, 2);
        OrderResponse second = details.get(1);
        when(orderService.getOrderByIdForUser(second.id(), userId)).thenReturn(new OrderResponse(
                second.id(), second.totalPrice(), second.status(), second.createdAt(), second.tickets(),
                details.getFirst().activity()));
        AssistantAnswer answer = service(prompt -> callTool(prompt, "get_my_upcoming_orders", "{}"))
                .ask("My orders", "conversation", userId);

        assertThat(answer.orderCards()).hasSize(2);
        assertThat(answer.orderCards()).extracting(AssistantOrderCard::name).containsExactly("Event 1", "Event 1");
        assertThat(answer.orderCards()).extracting(AssistantOrderCard::orderId).doesNotHaveDuplicates();
    }

    @Test
    void actionPaginationPreservesExactFiltersAndDoesNotCallTheModelAgain() {
        AtomicInteger modelCalls = new AtomicInteger();
        var service = service(prompt -> {
            modelCalls.incrementAndGet();
            callTool(prompt, "search_activities", """
                    {"text":"rock","city":"Amsterdam","category":"Concerts","dateFrom":"2026-05-01","dateTo":"2026-05-27"}
                    """);
        });
        var first = service.ask("Find rock concerts", "buttons", null);
        assertThat(first.actions()).extracting(AssistantAction::type).containsExactly(
                AssistantAction.Type.MORE_EVENTS, AssistantAction.Type.CHANGE_CITY, AssistantAction.Type.CHANGE_DATES);
        var second = service.askAction("buttons", null, first.actions().getFirst().id());

        assertThat(second.status()).isEqualTo(AssistantStatus.OK);
        assertThat(second.cards()).extracting(AssistantEventCard::eventId)
                .containsExactlyElementsOf(events.subList(5, 10).stream().map(Activity::getId).toList());
        assertThat(second.hasMoreCards()).isFalse();
        assertThat(second.actions()).extracting(AssistantAction::type)
                .containsExactly(AssistantAction.Type.CHANGE_CITY, AssistantAction.Type.CHANGE_DATES);
        verify(activityService, times(2)).search(new ActivitySearchRequest("rock", null,
                LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 27), null, "Concerts", "Amsterdam"));
        assertThat(modelCalls).hasValue(1);
    }

    @Test
    void eventButtonsUseTheIssuedEventAndKeepCardsOutOfText() {
        AtomicInteger modelCalls = new AtomicInteger();
        var service = service(prompt -> {
            modelCalls.incrementAndGet();
            callTool(prompt, "search_activities", "{}");
        });
        var search = service.ask("Find events", "buttons", null);
        var event = events.get(1);
        when(activityService.getActivityById(event.getId())).thenReturn(event);
        var actions = search.cards().get(1).actions();
        assertThat(actions).extracting(AssistantAction::type)
                .containsExactly(AssistantAction.Type.EVENT_DETAILS, AssistantAction.Type.HOW_TO_BUY);
        var detail = service.askAction("buttons", null, actions.getFirst().id());
        assertThat(detail.cards()).hasSize(1);
        assertThat(detail.cards().getFirst().eventId()).isEqualTo(event.getId());
        assertThat(detail.cards().getFirst().description()).isEqualTo(event.getDescription());
        assertThat(detail.answer()).doesNotContain(event.getName(), event.getId().toString());
        assertThat(detail.actions()).isEmpty();
        var buy = service.askAction("buttons", null, actions.get(1).id());
        assertThat(buy.answer()).contains("seat map", "Buy").doesNotContain(event.getId().toString());
        assertThat(buy.cards().getFirst().url()).isEqualTo(search.cards().get(1).url());
        verify(activityService, never()).getSeatMap(any());
        assertThat(modelCalls).hasValue(1);
    }

    @Test
    void actionCannotBeUsedInAnotherConversationOrAccountOrAfterServerRestart() {
        var service = service(prompt -> callTool(prompt, "search_activities", "{}"));
        UUID user = UUID.randomUUID();
        var search = service.ask("Find events", "buttons", user);
        String id = search.actions().getFirst().id();
        for (var rejected : List.of(service.askAction("another-chat", user, id),
                service.askAction("buttons", UUID.randomUUID(), id),
                service.askAction("buttons", null, id),
                service.askAction("buttons", user, UUID.randomUUID().toString()),
                service(prompt -> {}).askAction("buttons", user, id))) {
            assertThat(rejected.status()).isEqualTo(AssistantStatus.ERROR);
            assertThat(rejected.cards()).isEmpty();
            assertThat(rejected.actions()).isEmpty();
        }
        verify(activityService, times(1)).search(any());
    }

    @Test
    void emptySearchOffersEditableCityAndDatesButNoExecutableContinuation() {
        when(activityService.search(any())).thenReturn(List.of());
        var service = service(prompt -> callTool(prompt, "search_activities", "{}"));
        var response = service.ask("Find events", "buttons", null);
        assertThat(response.actions()).extracting(AssistantAction::type)
                .containsExactly(AssistantAction.Type.CHANGE_CITY, AssistantAction.Type.CHANGE_DATES);
        assertThat(response.actions()).allMatch(action -> action.kind() == AssistantAction.Kind.FILL_INPUT);
        assertThat(service.askAction("buttons", null, response.actions().getFirst().id()).status()).isEqualTo(AssistantStatus.ERROR);
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "cs", "sk"})
    void labelsAndActionRepliesUseTheIssuedLanguage(String language) {
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.forLanguageTag(language));
        var service = service(prompt -> callTool(prompt, "search_activities", "{}"));
        var response = service.ask("Find events", "buttons", null);
        var action = response.actions().getFirst();
        assertThat(action.label()).isEqualTo(AssistantActions.label(action.type(), language));
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        var more = service.askAction("buttons", null, action.id());
        assertThat(more.answer()).isEqualTo(AssistantActions.reply(action.type(), false, language));
        assertThat(more.cards().getFirst().actions().getFirst().label())
                .isEqualTo(AssistantActions.label(AssistantAction.Type.EVENT_DETAILS, language));
    }

    @Test
    void favoritesAndOrdersHaveIndependentTypedPagination() {
        UUID user = signIn();
        when(favoriteService.getFavoriteActivities(user)).thenReturn(events);
        var favoritesService = service(prompt -> callTool(prompt, "get_my_favorite_activities", "{}"));
        var firstFavorites = favoritesService.ask("My favorites", "favorites", user);
        var favoriteAction = firstFavorites.actions().getFirst();
        assertThat(favoriteAction.type()).isEqualTo(AssistantAction.Type.MORE_FAVORITES);
        var moreFavorites = favoritesService.askAction("favorites", user, favoriteAction.id());
        assertThat(moreFavorites.cards()).extracting(AssistantEventCard::eventId)
                .containsExactlyElementsOf(events.subList(5, 10).stream().map(Activity::getId).toList());

        var orders = stubOrders(user, 9);
        var ordersService = service(prompt -> callTool(prompt, "get_my_upcoming_orders", "{}"));
        var firstOrders = ordersService.ask("My orders", "orders", user);
        var orderAction = firstOrders.actions().getFirst();
        assertThat(orderAction.type()).isEqualTo(AssistantAction.Type.MORE_ORDERS);
        var moreOrders = ordersService.askAction("orders", user, orderAction.id());
        assertThat(moreOrders.orderCards()).extracting(AssistantOrderCard::orderId)
                .containsExactlyElementsOf(orders.subList(5, 9).stream().map(OrderResponse::id).toList());
        assertThat(moreOrders.actions()).isEmpty();
        assertThat(moreOrders.hasMoreCards()).isFalse();
    }

    @Test
    void mixedListsContinueAfterVisibleCardsWithoutSkippingHiddenResults() {
        UUID user = signIn();
        var orders = stubOrders(user, 9);
        var service = service(prompt -> {
            callTool(prompt, "search_activities", "{}");
            callTool(prompt, "get_my_upcoming_orders", "{}");
        });
        var first = service.ask("Find events and my orders", "mixed", user);
        assertThat(first.cards()).hasSize(3);
        assertThat(first.orderCards()).hasSize(2);
        var nextEvents = service.askAction("mixed", user, first.actions().getFirst().id());
        var nextOrders = service.askAction("mixed", user, first.actions().get(1).id());
        assertThat(nextEvents.cards().getFirst().eventId()).isEqualTo(events.get(3).getId());
        assertThat(nextOrders.orderCards().getFirst().orderId()).isEqualTo(orders.get(2).id());
    }

    @Test
    void actionResultsRemainInTheSameTwentyMessageMemoryWindow() {
        AtomicInteger calls = new AtomicInteger();
        var service = service(prompt -> {
            if (calls.getAndIncrement() == 0) {
                callTool(prompt, "search_activities", "{}");
            } else {
                assertThat(prompt.getInstructions()).hasSizeLessThanOrEqualTo(22);
                assertThat(prompt.getInstructions().stream().map(message -> message.getText()).toList())
                        .anyMatch(text -> text.contains("Event 6") && text.contains(events.get(5).getId().toString()));
            }
        });
        var response = service.ask("Find events", "memory", null);
        for (int i = 0; i < 12; i++) {
            service.askAction("memory", null, response.actions().getFirst().id());
        }
        service.ask("Tell me about the first result", "memory", null);
        assertThat(calls).hasValue(2);
    }

    @Test
    void actionFailureDoesNotReturnStaleCardsOrAnotherContinuation() {
        var service = service(prompt -> callTool(prompt, "search_activities", "{}"));
        var first = service.ask("Find events", "buttons", null);
        when(activityService.search(any())).thenThrow(new IllegalStateException("Database unavailable"));
        var failed = service.askAction("buttons", null, first.actions().getFirst().id());
        assertThat(failed.status()).isEqualTo(AssistantStatus.ERROR);
        assertThat(failed.cards()).isEmpty();
        assertThat(failed.actions()).isEmpty();
        assertThat(failed.hasMoreCards()).isFalse();
    }

    @Test
    void filteredOrderPaginationKeepsCityCategoryAndExpandedMonthRangeWithoutModelCalls() {
        UUID user = signIn();
        var details = stubOrders(user, 9);
        var filter = cz.fit.cvut.seatlock.dto.OrderSearchFilter.parse("Amsterdam", "Concerts", "2030-05", "2030-06");
        when(orderService.getUpcomingOrdersByUserId(user, filter)).thenReturn(details.stream().map(detail -> {
            Order order = new Order();
            order.setId(detail.id());
            return order;
        }).toList());
        AtomicInteger calls = new AtomicInteger();
        var service = service(prompt -> {
            calls.incrementAndGet();
            callTool(prompt, "get_my_upcoming_orders", """
                    {"city":"Amsterdam","category":"Concerts","dateFrom":"2030-05","dateTo":"2030-06"}
                    """);
        });
        var first = service.ask("My concerts in May and June 2030 in Amsterdam", "filtered", user);
        assertThat(first.status()).isEqualTo(AssistantStatus.OK);
        assertThat(first.orderCards()).hasSize(5);
        var more = service.askAction("filtered", user, first.actions().getFirst().id());
        assertThat(more.orderCards()).extracting(AssistantOrderCard::orderId)
                .containsExactlyElementsOf(details.subList(5, 9).stream().map(OrderResponse::id).toList());
        assertThat(more.hasMoreCards()).isFalse();
        verify(orderService, times(2)).getUpcomingOrdersByUserId(user, filter);
        verify(orderService, never()).getUpcomingOrdersByUserId(user);
        assertThat(calls).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"dateFrom\":\"2030-06\",\"dateTo\":\"2030-05\"}", "{\"dateFrom\":\"2030-02-30\"}"})
    void invalidOrderDatesFailBeforeReadingOrders(String input) {
        UUID user = signIn();
        var response = service(prompt -> callTool(prompt, "get_my_upcoming_orders", input)).ask("My orders", "invalid", user);
        assertThat(response.status()).isEqualTo(AssistantStatus.ERROR);
        assertThat(response.orderCards()).isEmpty();
        verifyNoInteractions(orderService);
    }

    @Test
    void pastOrderPaginationKeepsItsPeriodAndFiltersWithoutCallingUpcomingOrModelAgain() {
        UUID user = signIn();
        var details = stubOrders(user, 9);
        var filter = cz.fit.cvut.seatlock.dto.OrderSearchFilter.parse("Amsterdam", "Concerts", "2025-05", "2025-06");
        for (var detail : details) {
            var activity = detail.activity();
            when(orderService.getOrderByIdForUser(detail.id(), user)).thenReturn(new OrderResponse(
                    detail.id(), detail.totalPrice(), detail.status(), detail.createdAt(), detail.tickets(),
                    new OrderActivityResponse(activity.name(), activity.date().replace("2030", "2025"),
                            activity.startTime(), activity.endTime(), activity.description(), activity.hall())));
        }
        when(orderService.getPastOrdersByUserId(user, filter)).thenReturn(details.stream().map(detail -> {
            Order order = new Order(); order.setId(detail.id()); return order;
        }).toList());
        AtomicInteger calls = new AtomicInteger();
        var service = service(prompt -> {
            calls.incrementAndGet();
            callTool(prompt, "get_my_past_orders", """
                    {"city":"Amsterdam","category":"Concerts","dateFrom":"2025-05","dateTo":"2025-06"}
                    """);
        });
        var first = service.ask("Which concerts did I go to in Amsterdam in May and June 2025?", "past", user);
        assertThat(first.status()).isEqualTo(AssistantStatus.OK);
        assertThat(first.orderCards()).hasSize(5).allMatch(card -> card.date().startsWith("2025-"));
        assertThat(first.actions().getFirst().type()).isEqualTo(AssistantAction.Type.MORE_ORDERS);
        var more = service.askAction("past", user, first.actions().getFirst().id());
        assertThat(more.orderCards()).extracting(AssistantOrderCard::orderId)
                .containsExactlyElementsOf(details.subList(5, 9).stream().map(OrderResponse::id).toList());
        assertThat(more.actions()).isEmpty();
        verify(orderService, times(2)).getPastOrdersByUserId(user, filter);
        verify(orderService, never()).getUpcomingOrdersByUserId(user);
        verify(orderService, never()).getUpcomingOrdersByUserId(any(), any());
        assertThat(calls).hasValue(1);
    }

    @Test
    void guestPastOrderRequestRequiresSignInAndDoesNotReadOrders() {
        var response = service(prompt -> callTool(prompt, "get_my_past_orders", "{\"dateFrom\":\"2025-05\"}"))
                .ask("My past orders", "guest-past", null);
        assertThat(response.status()).isEqualTo(AssistantStatus.AUTH_REQUIRED);
        assertThat(response.orderCards()).isEmpty();
        verifyNoInteractions(orderService);
    }

    @Test
    void invalidPastRangeFailsBeforeReadingOrders() {
        UUID user = signIn();
        var response = service(prompt -> callTool(prompt, "get_my_past_orders",
                "{\"dateFrom\":\"2025-06\",\"dateTo\":\"2025-05\"}")).ask("My past orders", "invalid-past", user);
        assertThat(response.status()).isEqualTo(AssistantStatus.ERROR);
        assertThat(response.actions()).isEmpty();
        verifyNoInteractions(orderService);
    }

    @Test
    void emptyPastOrdersReturnOkWithoutStaleCardsOrContinuation() {
        UUID user = signIn();
        when(orderService.getPastOrdersByUserId(user)).thenReturn(List.of());
        var response = service(prompt -> callTool(prompt, "get_my_past_orders", "{}"))
                .ask("My past orders", "empty-past", user);
        assertThat(response.status()).isEqualTo(AssistantStatus.OK);
        assertThat(response.orderCards()).isEmpty();
        assertThat(response.actions()).isEmpty();
        assertThat(response.hasMoreCards()).isFalse();
        verify(orderService).getPastOrdersByUserId(user);
    }

    private UUID signIn() {
        UUID userId = UUID.randomUUID();
        var principal = new SeatlockUserDetails(userId, "test@example.com", "unused", List.of());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return userId;
    }

    private List<OrderResponse> stubOrders(UUID userId, int count) {
        List<Order> orders = new java.util.ArrayList<>();
        List<OrderResponse> details = new java.util.ArrayList<>();
        for (int number = 1; number <= count; number++) {
            Order order = new Order();
            order.setId(UUID.randomUUID());
            User user = new User();
            user.setId(userId);
            order.setUser(user);
            orders.add(order);
            OrderResponse detail = new OrderResponse(order.getId(), 1200.0, "PAID", "2029-12-01T10:00:00",
                    List.of(new OrderTicketResponse(UUID.randomUUID(), 8, 3),
                            new OrderTicketResponse(UUID.randomUUID(), 7, 3)),
                    new OrderActivityResponse("Event " + number, "2030-05-%02d".formatted(number),
                            "12:00:00", "14:00:00", "Description", hall));
            details.add(detail);
            when(orderService.getOrderByIdForUser(order.getId(), userId)).thenReturn(detail);
        }
        when(orderService.getUpcomingOrdersByUserId(userId)).thenReturn(orders);
        return details;
    }

    @Test
    void everyTurnReceivesTodaysDateForRelativeDateQuestions() {
        var today = LocalDate.now(java.time.ZoneId.of("Europe/Prague"));
        AssistantService service = service(prompt -> {
            String system = prompt.getInstructions().stream()
                    .filter(org.springframework.ai.chat.messages.SystemMessage.class::isInstance)
                    .map(message -> message.getText()).reduce("", (first, second) -> first + second);
            assertThat(system).contains("Current date (Europe/Prague): " + today);
        });

        assertThat(service.ask("This weekend?", "date-test", null).status()).isEqualTo(AssistantStatus.OK);
        assertThat(service.ask("And next week?", "date-test", null).status()).isEqualTo(AssistantStatus.OK);
    }

    private AssistantService service(Consumer<Prompt> executeTools) {
        return service(executeTools, "Here are the events.");
    }

    private AssistantService service(Consumer<Prompt> executeTools, String reply) {
        ChatModel model = new ChatModel() {
            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                executeTools.accept(prompt);
                return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
            }
        };
        var beans = new StaticListableBeanFactory();
        beans.addBean("chatClientBuilder", ChatClient.builder(model));
        return new AssistantService(beans.getBeanProvider(ChatClient.Builder.class), tools, "test-key");
    }

    private static void callTool(Prompt prompt, String name, String input) {
        ToolCallingChatOptions options = (ToolCallingChatOptions) prompt.getOptions();
        var callback = options.getToolCallbacks().stream()
                .filter(tool -> tool.getToolDefinition().name().equals(name)).findFirst().orElseThrow();
        assertThat(callback.getToolDefinition().inputSchema()).doesNotContain("toolContext");
        callback.call(input, new ToolContext(options.getToolContext()));
    }
}
