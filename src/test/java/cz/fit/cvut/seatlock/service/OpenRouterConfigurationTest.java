package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.Activity;
import cz.fit.cvut.seatlock.domain.Hall;
import cz.fit.cvut.seatlock.repository.ActivityCategoryRepository;
import cz.fit.cvut.seatlock.repository.HallRepository;
import cz.fit.cvut.seatlock.repository.PerformerRepository;
import cz.fit.cvut.seatlock.repository.TicketRepository;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.jupiter.api.Test;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;

class OpenRouterConfigurationTest {

    @Test
    void sendsRequestsToOpenRouterWithDefaultModel() throws IOException {
        assertOpenRouterRequest("openai/gpt-4o-mini");
    }

    @Test
    void sendsRequestsWithConfiguredOpenRouterModel() throws IOException {
        assertOpenRouterRequest("example/custom-model", "OPENROUTER_MODEL=example/custom-model");
    }

    @Test
    void toolRoundTripCollectsCardsWithoutNetworkOrRealData() throws IOException {
        var activityService = mock(ActivityService.class);
        var hallRepository = mock(HallRepository.class);
        var hall = new Hall("Example Hall", "Example Street", "Example City");
        hall.setId(UUID.randomUUID());
        List<Activity> events = IntStream.rangeClosed(1, 6).mapToObj(number -> {
            var event = new Activity();
            event.setId(UUID.randomUUID());
            event.setName("Example Event " + number);
            event.setDate(LocalDate.of(2030, 5, number));
            event.setStartTime(LocalTime.of(12, 0));
            event.setEndTime(LocalTime.of(14, 0));
            event.setHallId(hall.getId());
            event.setActivityCategoryId(UUID.randomUUID());
            return event;
        }).toList();
        when(activityService.search(any())).thenReturn(events);
        when(hallRepository.findAllByIds(anyList())).thenReturn(List.of(hall));
        var tools = new AssistantTools(activityService, mock(OrderService.class), mock(FavoriteService.class),
                mock(TicketRepository.class), hallRepository, mock(ActivityCategoryRepository.class),
                mock(PerformerRepository.class));
        AtomicInteger requests = new AtomicInteger();
        var sources = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));

        new ApplicationContextRunner()
                .withInitializer(context -> sources.forEach(source ->
                        context.getEnvironment().getPropertySources().addLast(source)))
                .withConfiguration(AutoConfigurations.of(OpenAiChatAutoConfiguration.class))
                .withPropertyValues("OPENROUTER_API_KEY=test-openrouter-key")
                .withBean(ToolCallingManager.class, () -> ToolCallingManager.builder().build())
                .withBean(OpenAiHttpClientBuilderCustomizer.class, () -> builder -> builder.interceptor(chain -> {
                    Buffer body = new Buffer();
                    chain.request().body().writeTo(body);
                    String requestBody = body.readUtf8();
                    String completion;
                    if (requests.getAndIncrement() == 0) {
                        assertThat(requestBody).contains("search_activities").doesNotContain("seatlock.eventCards");
                        completion = """
                                {"id":"test-tools","object":"chat.completion","created":0,
                                 "model":"openai/gpt-4o-mini","choices":[{"index":0,
                                 "message":{"role":"assistant","content":null,"tool_calls":[{
                                   "id":"test-call","type":"function",
                                   "function":{"name":"search_activities","arguments":"{}"}}]},
                                 "finish_reason":"tool_calls"}]}
                                """;
                    } else {
                        assertThat(requestBody).contains("Example Event 1", "Example Hall");
                        completion = """
                                {"id":"test-answer","object":"chat.completion","created":0,
                                 "model":"openai/gpt-4o-mini","choices":[{"index":0,
                                 "message":{"role":"assistant","content":"Here are five events.\\n\\n- **Example Event 1** — 1 May, 12:00, Example Hall\\n- **Example Event 2** — 2 May, 12:00, Example Hall"},
                                 "finish_reason":"stop"}]}
                                """;
                    }
                    return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(200).message("OK")
                            .body(ResponseBody.create(completion, MediaType.get("application/json"))).build();
                }))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var beans = new StaticListableBeanFactory();
                    beans.addBean("builder", ChatClient.builder(context.getBean(OpenAiChatModel.class)));
                    var service = new AssistantService(beans.getBeanProvider(ChatClient.Builder.class), tools, "test-key");
                    var answer = service.ask("Find example events", "test-conversation", null);
                    assertThat(answer.answer()).isEqualTo("Here are five events.");
                    assertThat(answer.cards()).hasSize(5);
                    assertThat(answer.cards().getFirst().eventId()).isEqualTo(events.getFirst().getId());
                    assertThat(answer.hasMoreCards()).isTrue();
                    assertThat(requests).hasValue(2);
                });
    }

    private void assertOpenRouterRequest(String expectedModel, String... properties) throws IOException {
        var sources = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"));
        new ApplicationContextRunner()
                .withInitializer(context -> {
                    sources.forEach(source -> context.getEnvironment().getPropertySources().addLast(source));
                })
                .withConfiguration(AutoConfigurations.of(OpenAiChatAutoConfiguration.class))
                .withPropertyValues("OPENROUTER_API_KEY=test-openrouter-key")
                .withPropertyValues(properties)
                .withBean(ToolCallingManager.class, () -> mock(ToolCallingManager.class))
                .withBean(OpenAiHttpClientBuilderCustomizer.class, () -> builder -> builder.interceptor(chain -> {
                    var request = chain.request();
                    assertThat(request.url().toString())
                            .isEqualTo("https://openrouter.ai/api/v1/chat/completions");
                    assertThat(request.header("Authorization")).isEqualTo("Bearer test-openrouter-key");
                    Buffer body = new Buffer();
                    request.body().writeTo(body);
                    assertThat(body.readUtf8()).contains("\"model\":\"" + expectedModel + "\"");

                    // Return a completion without opening a socket or using a real API key.
                    return new Response.Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ResponseBody.create("""
                                    {
                                      "id": "test-completion",
                                      "object": "chat.completion",
                                      "created": 0,
                                      "model": "%s",
                                      "choices": [{
                                        "index": 0,
                                        "message": {"role": "assistant", "content": "Ahoj!"},
                                        "finish_reason": "stop"
                                      }]
                                    }
                                    """.formatted(expectedModel), MediaType.get("application/json")))
                            .build();
                }))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(OpenAiChatModel.class).call("Ahoj")).isEqualTo("Ahoj!");
                });
    }
}
