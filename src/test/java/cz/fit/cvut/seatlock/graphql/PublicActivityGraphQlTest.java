package cz.fit.cvut.seatlock.graphql;

import cz.fit.cvut.seatlock.config.GraphQlConfig;
import cz.fit.cvut.seatlock.dto.ActivityPage;
import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import cz.fit.cvut.seatlock.service.PublicActivityService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.GraphQlTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@GraphQlTest(PublicActivityResolver.class)
@Import({GraphQlConfig.class, GlobalGraphQLExceptionHandler.class})
class PublicActivityGraphQlTest {
    @Autowired GraphQlTester tester;
    @MockitoBean PublicActivityService service;

    @Test void bindsEveryFilterAndReturnsPageMetadataAndUnpagedCities() {
        when(service.getActivities(eq(2), eq(24), any())).thenReturn(new ActivityPage(List.of(), 49, 3, 2));
        when(service.getCities(any())).thenReturn(List.of("Brno", "Prague"));
        tester.document("""
                query($input:SearchInput) {
                  getPublicActivities(page:2,size:24,input:$input) { content { id } totalElements totalPages pageNumber }
                  getPublicActivityCities(input:$input)
                }
                """).variable("input", Map.of("text", "jazz", "date", "2035-05-02", "dateFrom", "2035-05-01",
                        "dateTo", "2035-05-31", "startTime", "12:00", "category", "Concert", "city", "Prague"))
                .execute().errors().verify()
                .path("getPublicActivities.totalElements").entity(Long.class).isEqualTo(49L)
                .path("getPublicActivities.totalPages").entity(Integer.class).isEqualTo(3)
                .path("getPublicActivities.pageNumber").entity(Integer.class).isEqualTo(2)
                .path("getPublicActivityCities").entityList(String.class).containsExactly("Brno", "Prague");
        var input = ArgumentCaptor.forClass(ActivitySearchRequest.class);
        verify(service).getActivities(eq(2), eq(24), input.capture());
        assertThat(input.getValue().city()).isEqualTo("Prague");
        assertThat(input.getValue().dateFrom()).isEqualTo(LocalDate.parse("2035-05-01"));
        assertThat(input.getValue().text()).isEqualTo("jazz");
    }

    @Test void supportsOmittedInputForTheInitialCatalogue() {
        when(service.getActivities(0, 24, null)).thenReturn(new ActivityPage(List.of(), 0, 0, 0));
        tester.document("{ getPublicActivities(page:0,size:24) { totalElements content { id } } }")
                .execute().errors().verify().path("getPublicActivities.content").entityList(Object.class).hasSize(0);
    }

    @ParameterizedTest
    @CsvSource({"-1,24", "0,0", "0,101"})
    void rejectsInvalidPaging(int page, int size) {
        tester.document("query($page:Int!,$size:Int!){getPublicActivities(page:$page,size:$size){totalElements}}")
                .variable("page", page).variable("size", size).execute().errors().satisfy(errors ->
                        assertThat(errors).isNotEmpty().allSatisfy(error -> assertThat(error.getErrorType()).isEqualTo(ErrorType.BAD_REQUEST)));
        verifyNoInteractions(service);
    }

    @Test void rejectsInvalidDateRangesBeforeReading() {
        tester.document("{getPublicActivities(page:0,size:24,input:{dateFrom:\"2035-06-01\",dateTo:\"2035-05-01\"}){totalElements}}")
                .execute().errors().satisfy(errors -> assertThat(errors).isNotEmpty().allSatisfy(error ->
                        assertThat(error.getErrorType()).isEqualTo(ErrorType.BAD_REQUEST)));
        verifyNoInteractions(service);
    }
}
