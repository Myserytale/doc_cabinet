package com.docvault.server.service;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.IndexResponse;
import co.elastic.clients.elasticsearch.indices.CreateIndexResponse;
import co.elastic.clients.elasticsearch.indices.ElasticsearchIndicesClient;
import co.elastic.clients.elasticsearch.indices.PutIndicesSettingsResponse;
import co.elastic.clients.transport.endpoints.BooleanResponse;
import com.docvault.server.dto.IndexedDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SearchServiceTest {

    private ElasticsearchClient elasticsearchClient;
    private ElasticsearchIndicesClient indicesClient;
    private SearchService searchService;

    @BeforeEach
    void setUp() {
        elasticsearchClient = mock(ElasticsearchClient.class);
        indicesClient = mock(ElasticsearchIndicesClient.class);
        when(elasticsearchClient.indices()).thenReturn(indicesClient);
        searchService = new SearchService(elasticsearchClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldRecoverLazilyAfterInitialStartupConnectionFailure() throws Exception {
        // First call during @PostConstruct fails (Elasticsearch still booting)
        // Second call during indexDocument succeeds and creates the index
        when(indicesClient.exists(any(Function.class)))
                .thenThrow(new IOException("Connection refused"))
                .thenReturn(new BooleanResponse(false));
        when(indicesClient.create(any(Function.class)))
                .thenReturn(mock(CreateIndexResponse.class));
        when(indicesClient.putSettings(any(Function.class)))
                .thenReturn(mock(PutIndicesSettingsResponse.class));
        when(elasticsearchClient.index(any(Function.class)))
                .thenReturn(mock(IndexResponse.class));

        // Startup initIndex must NOT throw even if Elasticsearch is unreachable
        assertDoesNotThrow(() -> searchService.initIndex());

        // Subsequent indexing retries index initialization and succeeds
        IndexedDocument doc = new IndexedDocument(
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                "Test Doc",
                "test.txt",
                "text/plain",
                42L,
                "abc123",
                null,
                null,
                "hello world",
                Instant.now()
        );
        assertDoesNotThrow(() -> searchService.indexDocument(doc));

        verify(indicesClient, times(2)).exists(any(Function.class));
        verify(indicesClient, times(1)).create(any(Function.class));
        verify(indicesClient, times(1)).putSettings(any(Function.class));
        verify(elasticsearchClient, times(1)).index(any(Function.class));

        // Third operation should skip exists/create because index is now initialized
        assertDoesNotThrow(() -> searchService.indexDocument(doc));
        verify(indicesClient, times(2)).exists(any(Function.class));
        verify(elasticsearchClient, times(2)).index(any(Function.class));
    }
}
