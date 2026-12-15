package cz.fit.cvut.seatlock.graphql;

import cz.fit.cvut.seatlock.dto.ActivityPage;
import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import cz.fit.cvut.seatlock.service.PublicActivityService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;
import org.springframework.validation.annotation.Validated;

import java.util.List;

@Controller
@Validated
@RequiredArgsConstructor
public class PublicActivityResolver {
    private final PublicActivityService service;

    @QueryMapping
    public ActivityPage getPublicActivities(@Argument @Min(0) int page, @Argument @Min(1) @Max(100) int size,
                                            @Argument @Valid ActivitySearchRequest input) {
        return service.getActivities(page, size, input);
    }

    @QueryMapping
    public List<String> getPublicActivityCities(@Argument @Valid ActivitySearchRequest input) {
        return service.getCities(input);
    }
}
