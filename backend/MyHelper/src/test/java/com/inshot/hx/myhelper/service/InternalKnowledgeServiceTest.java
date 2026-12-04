package com.inshot.hx.myhelper.service;

import com.google.common.util.concurrent.Futures;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.ValueFactory;
import io.qdrant.client.grpc.Common.PointId;
import io.qdrant.client.grpc.Points.RetrievedPoint;
import io.qdrant.client.grpc.Points.ScrollPoints;
import io.qdrant.client.grpc.Points.ScrollResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreProperties;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InternalKnowledgeServiceTest {

    @Test
    void getAllDocumentsScrollsPayloadOnlyAndOrdersChunksByIndex() throws Exception {
        var client = mock(QdrantClient.class);
        String firstPointId = UUID.randomUUID().toString();
        String secondPointId = UUID.randomUUID().toString();

        var firstPoint = point(firstPointId, "chunk 2", "network.md", 1);
        var secondPoint = point(secondPointId, "chunk 1", "network.md", 0);
        var firstPage = ScrollResponse.newBuilder()
                .addResult(firstPoint)
                .setNextPageOffset(pointId(firstPointId))
                .build();
        var secondPage = ScrollResponse.newBuilder().addResult(secondPoint).build();
        var responses = List.of(firstPage, secondPage).iterator();
        when(client.scrollAsync(any(ScrollPoints.class)))
                .thenAnswer(invocation -> Futures.immediateFuture(responses.next()));

        var properties = new QdrantVectorStoreProperties();
        properties.setCollectionName("internal-knowledge");
        properties.setContentFieldName("doc_content");
        var service = new InternalKnowledgeService(mock(VectorStore.class), client, properties);

        var snapshot = service.getAllDocuments();

        assertEquals(List.of(secondPointId, firstPointId),
                snapshot.indexedIdsBySource().get("network.md"));
        assertEquals("chunk 1", snapshot.vectorStore().get(secondPointId).text());
        assertEquals(0L, snapshot.vectorStore().get(secondPointId).metadata().get("chunk_index"));

        var requests = ArgumentCaptor.forClass(ScrollPoints.class);
        verify(client, times(2)).scrollAsync(requests.capture());
        assertEquals("internal-knowledge", requests.getAllValues().getFirst().getCollectionName());
        assertEquals(firstPointId, requests.getAllValues().getLast().getOffset().getUuid());
        assertTrue(requests.getAllValues().stream()
                .allMatch(request -> request.getWithPayload().getEnable()));
        assertFalse(requests.getAllValues().stream()
                .anyMatch(request -> request.getWithVectors().getEnable()));
    }

    private static RetrievedPoint point(String id, String content, String source, long chunkIndex) {
        return RetrievedPoint.newBuilder()
                .setId(pointId(id))
                .putPayload("doc_content", ValueFactory.value(content))
                .putPayload("source", ValueFactory.value(source))
                .putPayload("chunk_index", ValueFactory.value(chunkIndex))
                .build();
    }

    private static PointId pointId(String id) {
        return PointId.newBuilder().setUuid(id).build();
    }
}
