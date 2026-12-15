package cz.fit.cvut.seatlock.graphql;

import cz.fit.cvut.seatlock.domain.Activity;
import cz.fit.cvut.seatlock.domain.ActivityCategory;
import cz.fit.cvut.seatlock.domain.Hall;
import cz.fit.cvut.seatlock.domain.Performer;
import cz.fit.cvut.seatlock.dto.ActivityPage;
import cz.fit.cvut.seatlock.dto.ActivityRequest;
import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import cz.fit.cvut.seatlock.dto.SeatMapResponse;
import cz.fit.cvut.seatlock.dto.SetOffersInput;
import cz.fit.cvut.seatlock.repository.ActivityCategoryRepository;
import cz.fit.cvut.seatlock.repository.HallRepository;
import cz.fit.cvut.seatlock.repository.PerformerRepository;
import cz.fit.cvut.seatlock.service.ActivityService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.validation.annotation.Validated;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Controller
@Validated
@RequiredArgsConstructor
public class ActivityResolver {
    private final ActivityService activityService;
    private final cz.fit.cvut.seatlock.security.AccountRestrictions restrictions;
    private final HallRepository hallRepository;
    private final ActivityCategoryRepository activityCategoryRepository;
    private final PerformerRepository performerRepository;

    @PreAuthorize("hasRole('ORGANIZATION')")
    @MutationMapping
    public Boolean createActivity(@Argument @Valid ActivityRequest input) {
        restrictions.requireManagement();
        return activityService.createActivity(input);
    }

    @PreAuthorize("hasRole('ORGANIZATION')")
    @MutationMapping
    public Boolean setOffers(@Argument UUID activityId, @Argument @Valid SetOffersInput input) {
        restrictions.requireManagement();
        return activityService.setOffers(activityId, input);
    }

    @PreAuthorize("hasRole('ORGANIZATION')")
    @MutationMapping
    public Boolean deleteActivity(@Argument UUID id) {
        restrictions.requireManagement();
        return activityService.deleteActivity(id);
    }

    @PreAuthorize("hasRole('ORGANIZATION')")
    @MutationMapping
    public Boolean updateActivity(@Argument @Valid ActivityRequest input, @Argument UUID id) {
        restrictions.requireManagement();
        return activityService.updateActivity(input, id);
    }

    @QueryMapping
    public ActivityPage getAllActivities(
            @Argument @Min(value = 0, message = "Page number must not be negative") int page,
            @Argument @Min(value = 1, message = "Page size must be greater than zero") int size) {
        return activityService.getAllActivities(page, size);
    }

    @QueryMapping
    public Activity getActivityById(@Argument UUID id) {
        return activityService.getActivityById(id);
    }

    @QueryMapping
    public List<Activity> searchActivities(@Argument @Valid ActivitySearchRequest input){
        return activityService.search(input);
    }

    @QueryMapping
    public List<String> getCities() {
        return activityService.getCities();
    }

    @QueryMapping
    public SeatMapResponse getSeatMap(@Argument UUID id) {
        return activityService.getSeatMap(id);
    }

    @BatchMapping
    public Map<Activity, Hall> hall(List<Activity> activities) {
        List<UUID> hallIds = activities.stream()
                .map(Activity::getHallId)
                .toList();
        Map<UUID, Hall> hallById = hallRepository.findAllByIds(hallIds).stream()
                .collect(Collectors.toMap(Hall::getId, h -> h));
        return activities.stream()
                .collect(Collectors.toMap(a -> a, a -> hallById.get(a.getHallId())));
    }

    @BatchMapping
    public Map<Activity, ActivityCategory> category(List<Activity> activities) {
        List<UUID> categoryIds = activities.stream()
                .map(Activity::getActivityCategoryId)
                .toList();
        Map<UUID, ActivityCategory> categoryById = activityCategoryRepository.findAllByIds(categoryIds).stream()
                .collect(Collectors.toMap(ActivityCategory::getId, c -> c));
        return activities.stream()
                .collect(Collectors.toMap(a -> a, a -> categoryById.get(a.getActivityCategoryId())));
    }

    @BatchMapping
    public Map<Activity, List<Performer>> performers(List<Activity> activities) {
        List<UUID> activityIds = activities.stream()
                .map(Activity::getId)
                .toList();
        Map<UUID, List<Performer>> performersByActivityId =
                performerRepository.findAllByActivityIds(activityIds);
        return activities.stream()
                .collect(Collectors.toMap(a -> a, a -> performersByActivityId.getOrDefault(a.getId(), new ArrayList<>())));
    }
}
