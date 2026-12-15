package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.ActivityPage;
import cz.fit.cvut.seatlock.dto.ActivitySearchRequest;
import cz.fit.cvut.seatlock.es_documents.PublicActivitySearch;
import cz.fit.cvut.seatlock.repository.PublicActivityRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class PublicActivityService {
    private final PublicActivityRepository repository;
    private final PublicActivitySearch search;

    public ActivityPage getActivities(int page, int size, ActivitySearchRequest input) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid page or size (1..100)");
        var filters = input == null ? emptyFilters() : input;
        var now = repository.now();
        return repository.findPage(filters, search.matchingIds(filters.text()), now, page, size);
    }

    public List<String> getCities(ActivitySearchRequest input) {
        var filters = input == null ? emptyFilters() : input;
        var now = repository.now();
        return repository.findCities(filters, search.matchingIds(filters.text()), now);
    }

    private ActivitySearchRequest emptyFilters() {
        return new ActivitySearchRequest(null, null, null, null, null, null, null);
    }
}
