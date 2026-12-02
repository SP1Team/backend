package cz.fit.cvut.seatlock.graphql;

import cz.fit.cvut.seatlock.config.GraphQlConfig;
import cz.fit.cvut.seatlock.dto.AssistantAnswer;
import cz.fit.cvut.seatlock.dto.AssistantEventCard;
import cz.fit.cvut.seatlock.dto.AssistantStatus;
import cz.fit.cvut.seatlock.dto.AssistantAction;
import cz.fit.cvut.seatlock.dto.AssistantOrderCard;
import cz.fit.cvut.seatlock.dto.AssistantOrderSeat;
import cz.fit.cvut.seatlock.service.AssistantService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.GraphQlTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;
import java.util.ArrayList;
import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;
import tools.jackson.databind.json.JsonMapper;

import static org.mockito.Mockito.when;

@GraphQlTest(AssistantResolver.class)
@Import(GraphQlConfig.class)
class AssistantCardsGraphQlTest {

    private static final String DOCUMENT = """
            mutation {
              askAssistant(question: "Find events", conversationId: "test") {
                answer conversationId hasMoreCards status
                actions { id type kind label question }
                cards { type eventId name date startTime endTime hallName city description url
                  actions { id type kind label question }
                }
                orderCards {
                  type orderId name date startTime endTime hallName city
                  seats { rowNumber seatNumber }
                  totalPrice orderStatus url
                }
              }
            }
            """;

    @Autowired
    private GraphQlTester graphQlTester;

    @MockitoBean
    private AssistantService assistantService;

    @BeforeEach
    void anonymousVisitor() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "test", "anonymousUser", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void exposesCardFieldsAndNullableDetailsThroughGraphQl() {
        UUID id = UUID.randomUUID();
        var card = new AssistantEventCard("event", id, "Raw Power Rock", "2026-05-17", "12:00", "14:00",
                "Ziggo Dome", "Amsterdam", null, "/event/" + id + "/seatmap");
        when(assistantService.ask("Find events", "test", null))
                .thenReturn(new AssistantAnswer("Found events", "test", List.of(card), true));

        graphQlTester.document(DOCUMENT).execute().errors().verify()
                .path("askAssistant.cards[0].eventId").entity(String.class).isEqualTo(id.toString())
                .path("askAssistant.cards[0].url").entity(String.class).isEqualTo(card.url())
                .path("askAssistant.cards[0].description").valueIsNull()
                .path("askAssistant.cards[0].startTime").entity(String.class).isEqualTo("12:00")
                .path("askAssistant.hasMoreCards").entity(Boolean.class).isEqualTo(true);
    }

    @Test
    void fallbackReturnsEmptyArrayAndNoMoreCards() {
        when(assistantService.ask("Find events", "test", null))
                .thenReturn(new AssistantAnswer("Unavailable", "test", AssistantStatus.AI_UNAVAILABLE));

        graphQlTester.document(DOCUMENT).execute().errors().verify()
                .path("askAssistant.cards").entityList(Object.class).hasSize(0)
                .path("askAssistant.actions").entityList(Object.class).hasSize(0)
                .path("askAssistant.orderCards").entityList(Object.class).hasSize(0)
                .path("askAssistant.hasMoreCards").entity(Boolean.class).isEqualTo(false);
    }

    @Test
    void existingClientsCanStillRequestOnlyText() {
        when(assistantService.ask("Find events", "test", null)).thenReturn(new AssistantAnswer("Found events", "test"));

        graphQlTester.document("""
                mutation { askAssistant(question: "Find events", conversationId: "test") { answer conversationId } }
                """).execute().errors().verify()
                .path("askAssistant.answer").entity(String.class).isEqualTo("Found events");
    }

    @Test
    void exposesTypedGlobalAndPerCardActions() {
        String actionId = UUID.randomUUID().toString();
        var action = new AssistantAction(actionId, AssistantAction.Type.EVENT_DETAILS,
                AssistantAction.Kind.SEND_MESSAGE, "More details", "More details: Raw Power Rock");
        UUID eventId = UUID.randomUUID();
        var card = new AssistantEventCard("event", eventId, "Raw Power Rock", "2030-05-17", null, null,
                null, null, null, "/event/" + eventId + "/seatmap").withActions(List.of(action));
        var fillInput = new AssistantAction(UUID.randomUUID().toString(), AssistantAction.Type.CHANGE_CITY,
                AssistantAction.Kind.FILL_INPUT, "Change city", "Change the city to ");
        when(assistantService.ask("Find events", "test", null)).thenReturn(new AssistantAnswer(
                "Found events", "test", List.of(card), false, AssistantStatus.OK, List.of(), List.of(fillInput)));
        graphQlTester.document(DOCUMENT).execute().errors().verify()
                .path("askAssistant.cards[0].actions[0].id").entity(String.class).isEqualTo(actionId)
                .path("askAssistant.cards[0].actions[0].type").entity(String.class).isEqualTo("EVENT_DETAILS")
                .path("askAssistant.cards[0].actions[0].kind").entity(String.class).isEqualTo("SEND_MESSAGE")
                .path("askAssistant.actions[0].kind").entity(String.class).isEqualTo("FILL_INPUT");
    }

    @Test
    void optionalActionIdRoutesToIssuedCommandAndDoesNotUseClientText() {
        String actionId = UUID.randomUUID().toString();
        when(assistantService.askAction("test", null, actionId)).thenReturn(new AssistantAnswer("Details", "test"));
        graphQlTester.document("""
                mutation($actionId: ID!) {
                  askAssistant(question: "Untrusted client text", conversationId: "test", actionId: $actionId) {
                    answer actions { id type kind label question }
                  }
                }
                """).variable("actionId", actionId).execute().errors().verify()
                .path("askAssistant.answer").entity(String.class).isEqualTo("Details");
        org.mockito.Mockito.verify(assistantService).askAction("test", null, actionId);
        org.mockito.Mockito.verify(assistantService, org.mockito.Mockito.never()).ask(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void exposesOrderCardsWithoutChangingEventCards() {
        UUID id = UUID.randomUUID();
        var order = new AssistantOrderCard("order", id, "Raw Power Rock", "2030-05-17", "12:00", "14:00",
                "Ziggo Dome", "Amsterdam", List.of(new AssistantOrderSeat(3, 7)), 600.0, "PAID", "/my-orders/" + id);
        when(assistantService.ask("Find events", "test", null))
                .thenReturn(new AssistantAnswer("Your order", "test", List.of(), false, AssistantStatus.OK, List.of(order)));

        graphQlTester.document(DOCUMENT).execute().errors().verify()
                .path("askAssistant.cards").entityList(Object.class).hasSize(0)
                .path("askAssistant.orderCards[0].orderId").entity(String.class).isEqualTo(id.toString())
                .path("askAssistant.orderCards[0].url").entity(String.class).isEqualTo(order.url())
                .path("askAssistant.orderCards[0].orderStatus").entity(String.class).isEqualTo("PAID")
                .path("askAssistant.orderCards[0].totalPrice").entity(Double.class).isEqualTo(600.0)
                .path("askAssistant.orderCards[0].seats[0].rowNumber").entity(Integer.class).isEqualTo(3)
                .path("askAssistant.orderCards[0].seats[0].seatNumber").entity(Integer.class).isEqualTo(7);
    }

    @Test
    void exportsGraphQlFixturesForTheExistingFrontendParser() throws Exception {
        UUID eventId = UUID.nameUUIDFromBytes("example-event".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        UUID orderId = UUID.nameUUIDFromBytes("example-order".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var event = new AssistantEventCard("event", eventId, "Example Concert", "2030-05-17", "12:00", "14:00",
                "Example Hall", "Prague", null, "/event/" + eventId + "/seatmap");
        var order = new AssistantOrderCard("order", orderId, "Example Concert", "2030-05-17", "12:00", "14:00",
                "Example Hall", "Prague", List.of(new AssistantOrderSeat(3, 7)), 600.0, "PAID", "/my-orders/" + orderId);
        List<AssistantAnswer> answers = new ArrayList<>();
        answers.add(new AssistantAnswer("Here are the events.", "test", List.of(event), true));
        answers.add(new AssistantAnswer("Your order.", "test", List.of(), false, AssistantStatus.OK, List.of(order)));
        answers.add(new AssistantAnswer("Mixed results.", "test", List.of(event), true, AssistantStatus.OK, List.of(order)));
        for (AssistantStatus status : AssistantStatus.values()) {
            answers.add(new AssistantAnswer("Example response.", "test", status));
        }
        List<Map<String, Object>> results = new ArrayList<>();
        for (AssistantAnswer answer : answers) {
            when(assistantService.ask("Find events", "test", null)).thenReturn(answer);
            Map<?, ?> data = graphQlTester.document(DOCUMENT).execute().errors().verify()
                    .path("askAssistant").entity(Map.class).get();
            results.add(Map.of("data", Map.of("askAssistant", data)));
        }
        Files.writeString(Path.of("/private/tmp/seatlock-assistant-client-contract.json"),
                JsonMapper.builder().build().writeValueAsString(results));
    }

    @ParameterizedTest
    @EnumSource(AssistantStatus.class)
    void exposesEachStatusAsANonNullGraphQlEnum(AssistantStatus status) {
        when(assistantService.ask("Find events", "test", null))
                .thenReturn(new AssistantAnswer("Reply", "test", status));

        graphQlTester.document(DOCUMENT).execute().errors().verify()
                .path("askAssistant.status").entity(String.class).isEqualTo(status.name())
                .path("askAssistant.cards").entityList(Object.class).hasSize(0)
                .path("askAssistant.hasMoreCards").entity(Boolean.class).isEqualTo(false);
    }
}
