package cz.fit.cvut.seatlock.es_documents;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class PublicActivitySearch {
    private final ElasticsearchOperations operations;

    public List<UUID> matchingIds(String text) {
        if (text == null || text.isBlank()) return null;
        var query = NativeQuery.builder()
                .withQuery(q -> q.multiMatch(m -> m.query(text)
                        .fields("name", "description", "performerNames")))
                .withPageable(PageRequest.of(0, 500))
                .build();
        List<UUID> ids = new ArrayList<>();
        // Scroll through every match: ES's default result size/window must not truncate SQL count or pages.
        try (var hits = operations.searchForStream(query, ActivityDocument.class)) {
            hits.forEachRemaining(hit -> ids.add(UUID.fromString(hit.getId())));
        }
        return ids;
    }
}
