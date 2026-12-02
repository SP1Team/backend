package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.Activity;
import cz.fit.cvut.seatlock.domain.ActivityCategory;
import cz.fit.cvut.seatlock.domain.Hall;
import cz.fit.cvut.seatlock.domain.Order;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.repository.*;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Opt-in acceptance check: real provider, exclusively invented data and mocked data sources. */
@EnabledIfEnvironmentVariable(named = "SEATLOCK_LIVE_ASSISTANT_TESTS", matches = "true")
class AssistantDialogueSmokeTest {

    @Test
    void acceptsMultilingualDialoguesWithSyntheticEventsAndOrders() throws Exception {
        String key = System.getenv("OPENROUTER_API_KEY");
        assertThat(key).isNotBlank();
        var activityService = mock(ActivityService.class);
        var orders = mock(OrderService.class);
        var favorites = mock(FavoriteService.class);
        var halls = mock(HallRepository.class);
        var categories = mock(ActivityCategoryRepository.class);
        var performers = mock(PerformerRepository.class);
        var tickets = mock(TicketRepository.class);
        UUID userId = id("synthetic-customer");
        var hall = new Hall("Example Concert Hall", "Example Street 1", "Prague");
        hall.setId(id("synthetic-hall"));
        var category = new ActivityCategory("Concert");
        category.setId(id("synthetic-category"));
        List<Activity> examples = new ArrayList<>(IntStream.rangeClosed(1, 16)
                .mapToObj(index -> event("Example Concert " + index, LocalDate.of(2030, 5, index), hall, category))
                .toList());
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Prague"));
        LocalDate saturday = today.getDayOfWeek() == DayOfWeek.SUNDAY ? today.minusDays(1)
                : today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY));
        examples.add(event("Example Weekend Concert", saturday, hall, category));
        AtomicReference<ActivitySearchRequest> search = new AtomicReference<>();
        when(activityService.search(any())).thenAnswer(invocation -> {
            ActivitySearchRequest input = invocation.getArgument(0);
            search.set(input);
            return examples.stream()
                    .filter(event -> input.city() == null || input.city().equals(hall.getCity()))
                    .filter(event -> input.category() == null || input.category().equals(category.getName()))
                    .filter(event -> input.dateFrom() == null || !event.getDate().isBefore(input.dateFrom()))
                    .filter(event -> input.dateTo() == null || !event.getDate().isAfter(input.dateTo()))
                    .filter(event -> input.text() == null || event.getName().toLowerCase(Locale.ROOT)
                            .contains(input.text().toLowerCase(Locale.ROOT)))
                    .toList();
        });
        for (Activity event : examples) {
            when(activityService.getActivityById(event.getId())).thenReturn(event);
            when(activityService.getSeatMap(event.getId())).thenReturn(new SeatMapResponse(List.of(), List.of()));
        }
        when(activityService.getCities()).thenReturn(List.of("Prague"));
        when(halls.findById(hall.getId())).thenReturn(Optional.of(hall));
        when(halls.findAllByIds(anyList())).thenReturn(List.of(hall));
        when(categories.findById(category.getId())).thenReturn(Optional.of(category));
        when(categories.findAllByIds(anyList())).thenReturn(List.of(category));
        when(categories.findAll()).thenReturn(List.of(category));
        when(performers.findAllByActivityIds(anyList())).thenReturn(Map.of());
        when(favorites.getFavoriteActivities(userId)).thenReturn(examples.subList(0, 16));
        List<Order> exampleOrders = IntStream.rangeClosed(1, 16).mapToObj(index -> {
            var order = new Order();
            order.setId(id("synthetic-order-" + index));
            return order;
        }).toList();
        when(orders.getUpcomingOrdersByUserId(userId)).thenReturn(exampleOrders);
        for (int index = 0; index < exampleOrders.size(); index++) {
            var event = examples.get(index);
            when(orders.getOrderByIdForUser(exampleOrders.get(index).getId(), userId)).thenReturn(new OrderResponse(
                    exampleOrders.get(index).getId(), 1200.0, "PAID", "2029-01-01T10:00:00",
                    List.of(new OrderTicketResponse(id("ticket-" + index), 7, 3)),
                    new OrderActivityResponse(event.getName(), event.getDate().toString(), "12:00", "14:00", null, hall)));
        }
        var tools = new AssistantTools(activityService, orders, favorites, tickets, halls, categories, performers);
        StringBuilder report = new StringBuilder("# Assistant acceptance check\n\nReal OpenRouter model; invented fixtures only.\n\n");
        try {
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(OpenAiChatAutoConfiguration.class))
                    .withPropertyValues("spring.ai.openai.base-url=https://openrouter.ai/api/v1",
                            "spring.ai.openai.api-key=" + key,
                            "spring.ai.openai.chat.model=" + System.getenv().getOrDefault("OPENROUTER_MODEL", "openai/gpt-4o-mini"),
                            "spring.ai.openai.chat.temperature=0.2", "spring.ai.openai.chat.max-tokens=600",
                            "spring.ai.openai.timeout=45s", "spring.ai.openai.max-retries=0")
                    .withBean(ToolCallingManager.class, () -> ToolCallingManager.builder().build())
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var beans = new StaticListableBeanFactory();
                        beans.addBean("builder", ChatClient.builder(context.getBean(OpenAiChatModel.class)));
                        var assistant = new AssistantService(beans.getBeanProvider(ChatClient.Builder.class), tools, key);
                        String english = UUID.randomUUID().toString();
                        var first = ask(assistant, "Find events in Prague from May 1 to May 31, 2030.", english, null, "en", report);
                        assertThat(first.cards()).hasSize(5);
                        assertThat(first.hasMoreCards()).isTrue();
                        var second = ask(assistant, "Show the next eight, without repeating those cards.", english, null, "en", report);
                        assertThat(second.cards()).hasSize(8);
                        assertThat(second.cards()).extracting(AssistantEventCard::eventId)
                                .doesNotContainAnyElementsOf(first.cards().stream().map(AssistantEventCard::eventId).toList());
                        var detail = ask(assistant, "Tell me about the second event from those last eight cards.", english, null, "en", report);
                        assertThat(detail.cards()).hasSize(1);
                        assertThat(detail.cards().getFirst().eventId()).isEqualTo(second.cards().get(1).eventId());
                        var thanks = ask(assistant, "Thank you!", english, null, "en", report);
                        assertThat(thanks.cards()).isEmpty();
                        var czech = ask(assistant, "Najdi akce v Praze od 1. do 31. května 2030.", UUID.randomUUID().toString(), null, "cs", report);
                        assertThat(czech.cards()).hasSize(5);
                        var slovak = ask(assistant, "Nájdi podujatia v Prahe od 1. do 31. mája 2030.", UUID.randomUUID().toString(), null, "sk", report);
                        assertThat(slovak.cards()).hasSize(5);
                        var weekend = ask(assistant, "Find events in Prague this coming weekend.", UUID.randomUUID().toString(), null, "en", report);
                        assertThat(search.get().dateFrom()).isEqualTo(saturday);
                        assertThat(search.get().dateTo()).isEqualTo(saturday.plusDays(1));
                        assertThat(weekend.cards()).hasSize(1);
                        var guest = ask(assistant, "Show my upcoming orders.", UUID.randomUUID().toString(), null, "en", report);
                        assertThat(guest.status()).isEqualTo(AssistantStatus.AUTH_REQUIRED);
                        assertThat(guest.orderCards()).isEmpty();
                        var principal = new SeatlockUserDetails(userId, "example@example.invalid", "unused", List.of());
                        SecurityContextHolder.getContext().setAuthentication(
                                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
                        var favorite = ask(assistant, "Ukáž moje obľúbené podujatia.", UUID.randomUUID().toString(), userId, "sk", report);
                        assertThat(favorite.cards()).hasSize(5);
                        String orderConversation = UUID.randomUUID().toString();
                        var mine = ask(assistant, "Ukaž moje objednávky na nadcházející akce.", orderConversation, userId, "cs", report);
                        assertThat(mine.orderCards()).hasSize(5);
                        var moreOrders = ask(assistant, "Ukaž dalších osm objednávek.", orderConversation, userId, "cs", report);
                        assertThat(moreOrders.orderCards()).hasSize(8);
                        assertThat(moreOrders.orderCards()).extracting(AssistantOrderCard::orderId)
                                .doesNotContainAnyElementsOf(mine.orderCards().stream().map(AssistantOrderCard::orderId).toList());
                        var empty = ask(assistant, "Find events in Prague from January 1 to January 2, 2040.", UUID.randomUUID().toString(), userId, "en", report);
                        assertThat(empty.cards()).isEmpty();
                        assertThat(empty.status()).isEqualTo(AssistantStatus.OK);
                    });
        } finally {
            SecurityContextHolder.clearContext();
            LocaleContextHolder.resetLocaleContext();
            Files.writeString(Path.of("/private/tmp/seatlock-assistant-dialogue-acceptance.md"), report.toString());
        }
    }

    private static AssistantAnswer ask(AssistantService assistant, String question, String conversation, UUID user,
                                       String language, StringBuilder report) {
        LocaleContextHolder.setLocale(Locale.forLanguageTag(language));
        AssistantAnswer answer = assistant.ask(question, conversation, user);
        int count = answer.cards().size() + answer.orderCards().size();
        report.append("## ").append(question).append("\n\n").append(answer.answer()).append("\n\n")
                .append("Status: ").append(answer.status()).append("; event cards: ").append(answer.cards().size())
                .append("; order cards: ").append(answer.orderCards().size()).append("; more: ")
                .append(answer.hasMoreCards()).append("\n\n");
        System.out.println("DIALOGUE CHECK [" + language + "]: " + question + " -> " + answer.status() + ", cards=" + count);
        assertThat(answer.status()).isNotIn(AssistantStatus.ERROR, AssistantStatus.AI_UNAVAILABLE);
        assertThat(count).isLessThanOrEqualTo(8);
        assertThat(answer.answer()).isNotBlank().doesNotContain("₽", "€", "$", "CZK", "Kč");
        assertThat(answer.cards()).allSatisfy(card -> assertThat(card.url()).isEqualTo("/event/" + card.eventId() + "/seatmap"));
        assertThat(answer.orderCards()).allSatisfy(card -> assertThat(card.url()).isEqualTo("/my-orders/" + card.orderId()));
        return answer;
    }

    private static Activity event(String name, LocalDate date, Hall hall, ActivityCategory category) {
        var event = new Activity();
        event.setId(id(name));
        event.setName(name);
        event.setDate(date);
        event.setStartTime(LocalTime.NOON);
        event.setEndTime(LocalTime.of(14, 0));
        event.setHallId(hall.getId());
        event.setActivityCategoryId(category.getId());
        event.setDescription("Example concert created solely for automated testing.");
        return event;
    }

    private static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
