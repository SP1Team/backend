package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.es_documents.ActivityDocument;
import cz.fit.cvut.seatlock.es_documents.PublicActivitySearch;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHitsIterator;
import org.springframework.data.elasticsearch.core.query.Query;

import java.util.*;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PublicActivitySearchTest {
    @Test void consumesAllScrollMatchesAndClosesItBeforeSqlPagination() {
        var operations = mock(ElasticsearchOperations.class);
        @SuppressWarnings("unchecked") SearchHitsIterator<ActivityDocument> hits = mock(SearchHitsIterator.class);
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 1205; i++) ids.add(UUID.randomUUID());
        doAnswer(invocation -> {
            Consumer<SearchHit<ActivityDocument>> consumer = invocation.getArgument(0);
            for (UUID id : ids) consumer.accept(new SearchHit<>("activities", id.toString(), null, 1,
                    null, null, null, null, null, null, new ActivityDocument()));
            return null;
        }).when(hits).forEachRemaining(any());
        when(operations.searchForStream(any(Query.class), eq(ActivityDocument.class))).thenReturn(hits);
        String text = "jazz \"quoted\" \\ query";

        assertThat(new PublicActivitySearch(operations).matchingIds(text)).containsExactlyElementsOf(ids);
        var query = ArgumentCaptor.forClass(Query.class);
        verify(operations).searchForStream(query.capture(), eq(ActivityDocument.class));
        var nativeQuery = (NativeQuery) query.getValue();
        assertThat(nativeQuery.getQuery().multiMatch().query()).isEqualTo(text);
        assertThat(nativeQuery.getQuery().multiMatch().fields()).containsExactly("name", "description", "performerNames");
        verify(hits).close();
    }

    @Test void blankTextDoesNotRequireElasticsearchAndAnEmptyMatchSetStaysEmpty() {
        var operations = mock(ElasticsearchOperations.class);
        var search = new PublicActivitySearch(operations);
        assertThat(search.matchingIds(null)).isNull();
        assertThat(search.matchingIds("   ")).isNull();
        verifyNoInteractions(operations);
        @SuppressWarnings("unchecked") SearchHitsIterator<ActivityDocument> hits = mock(SearchHitsIterator.class);
        when(operations.searchForStream(any(Query.class), eq(ActivityDocument.class))).thenReturn(hits);
        assertThat(search.matchingIds("absent")).isEmpty();
        verify(hits).close();
    }
}
