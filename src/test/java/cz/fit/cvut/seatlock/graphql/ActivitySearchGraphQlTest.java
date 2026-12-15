package cz.fit.cvut.seatlock.graphql;

import cz.fit.cvut.seatlock.config.GraphQlConfig;
import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import cz.fit.cvut.seatlock.repository.ActivityCategoryRepository;
import cz.fit.cvut.seatlock.repository.HallRepository;
import cz.fit.cvut.seatlock.repository.PerformerRepository;
import cz.fit.cvut.seatlock.service.ActivityService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.GraphQlTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@GraphQlTest(ActivityResolver.class)
@Import({GraphQlConfig.class, GlobalGraphQLExceptionHandler.class})
class ActivitySearchGraphQlTest {

    private static final String QUERY = """
            query SearchActivities($input: SearchInput!) {
              searchActivities(input: $input) { id name date }
            }
            """;

    @Autowired
    private GraphQlTester graphQlTester;

    @MockitoBean
    private ActivityService activityService;

    @MockitoBean
    private cz.fit.cvut.seatlock.security.AccountRestrictions restrictions;

    @MockitoBean
    private HallRepository hallRepository;

    @MockitoBean
    private ActivityCategoryRepository activityCategoryRepository;

    @MockitoBean
    private PerformerRepository performerRepository;

    @ParameterizedTest
    @MethodSource("validRanges")
    void bindsDateRangesBeforeSearching(Map<String, String> range, String expectedFrom, String expectedTo) {
        when(activityService.search(any())).thenReturn(List.of());
        Map<String, String> input = new HashMap<>(range);
        input.put("city", "Amsterdam");

        graphQlTester.document(QUERY).variable("input", input).execute()
                .errors().verify()
                .path("searchActivities").entityList(Object.class).hasSize(0);

        var captor = ArgumentCaptor.forClass(ActivitySearchRequest.class);
        verify(activityService).search(captor.capture());
        assertThat(captor.getValue().dateFrom()).isEqualTo(parseDate(expectedFrom));
        assertThat(captor.getValue().dateTo()).isEqualTo(parseDate(expectedTo));
        assertThat(captor.getValue().city()).isEqualTo("Amsterdam");
    }

    private static Stream<Arguments> validRanges() {
        return Stream.of(
                Arguments.of(Map.of("dateFrom", "2026-05-10", "dateTo", "2026-05-27"), "2026-05-10", "2026-05-27"),
                Arguments.of(Map.of("dateFrom", "2026-05-10"), "2026-05-10", null),
                Arguments.of(Map.of("dateTo", "2026-05-27"), null, "2026-05-27"),
                Arguments.of(Map.of("dateFrom", "2026-05-10", "dateTo", "2026-05-10"), "2026-05-10", "2026-05-10"),
                Arguments.of(Map.of(), null, null));
    }

    @ParameterizedTest
    @MethodSource("invalidRanges")
    void rejectsInvalidRangesBeforeSearching(Map<String, String> input) {
        graphQlTester.document(QUERY).variable("input", input).execute()
                .errors().satisfy(errors -> assertThat(errors).isNotEmpty().allSatisfy(error ->
                        assertThat(error.getErrorType()).isEqualTo(ErrorType.BAD_REQUEST)));

        verifyNoInteractions(activityService);
    }

    private static Stream<Arguments> invalidRanges() {
        return Stream.of(
                Arguments.of(Map.of("dateFrom", "2026-05-27", "dateTo", "2026-05-10")),
                Arguments.of(Map.of("dateFrom", "2026-05-99")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"from", "to"})
    void rejectsUnsupportedRangeFields(String field) {
        graphQlTester.document(QUERY).variable("input", Map.of(field, "2026-05-10")).execute()
                .errors().satisfy(errors -> assertThat(errors).isNotEmpty().allSatisfy(error -> {
                    assertThat(error.getErrorType()).isEqualTo(graphql.ErrorType.ValidationError);
                    assertThat(error.getMessage()).contains("'" + field + "'");
                }));

        verifyNoInteractions(activityService);
    }

    private static LocalDate parseDate(String value) {
        return value == null ? null : LocalDate.parse(value);
    }
}
