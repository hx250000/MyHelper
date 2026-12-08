package com.inshot.hx.myhelper.service;

import com.google.common.util.concurrent.Futures;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.response.KnowledgeDocumentSummary;
import com.inshot.hx.myhelper.repository.UserRepository;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.ValueFactory;
import io.qdrant.client.grpc.Common.Filter;
import io.qdrant.client.grpc.Common.PointId;
import io.qdrant.client.grpc.Points.RetrievedPoint;
import io.qdrant.client.grpc.Points.ScrollPoints;
import io.qdrant.client.grpc.Points.ScrollResponse;
import io.qdrant.client.grpc.Points.SearchPoints;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreProperties;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.qdrant.client.ConditionFactory.filter;
import static io.qdrant.client.ConditionFactory.matchKeyword;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class InternalKnowledgeServiceTest {

    @Test
    void searchSendsPublicOrExactPrivateScopeToQdrant() {
        var client = mock(QdrantClient.class);
        var embedding = mock(EmbeddingModel.class);
        when(embedding.embed("network")).thenReturn(new float[]{1.0f});
        when(client.searchAsync(any(SearchPoints.class))).thenReturn(Futures.immediateFuture(List.of()));

        var properties = new QdrantVectorStoreProperties();
        properties.setCollectionName("internal-knowledge");
        var vectorStore = QdrantVectorStore.builder(client, embedding)
                .collectionName(properties.getCollectionName())
                .build();
        var users = mock(UserService.class);
        var service = new InternalKnowledgeService(vectorStore, client, properties, users);

        service.searchFromPublicKb("network");
        service.searchFromUserKb("network", "user-a");
        service.searchFromUserKb("network", "user-b");

        verify(users).validateUser("user-a");
        verify(users).validateUser("user-b");
        var requests = ArgumentCaptor.forClass(SearchPoints.class);
        verify(client, times(3)).searchAsync(requests.capture());
        var searches = requests.getAllValues();
        assertEquals(scope("public", "public"), searches.get(0).getFilter());
        assertEquals(scope("private", "user-a"), searches.get(1).getFilter());
        assertEquals(scope("private", "user-b"), searches.get(2).getFilter());
        for (var search : searches) {
            assertEquals(5, search.getLimit());
            assertEquals(0.6f, search.getScoreThreshold());
        }
    }

    @Test
    void searchRejectsBlankQueryBeforeCallingVectorStore() {
        var vectorStore = mock(VectorStore.class);
        var service = new InternalKnowledgeService(vectorStore, mock(QdrantClient.class),
                new QdrantVectorStoreProperties(), mock(UserService.class));

        assertThrows(BusinessException.class, () -> service.searchFromPublicKb(" "));
        assertThrows(BusinessException.class, () -> service.searchFromUserKb(" ", "user-a"));
        verifyNoInteractions(vectorStore);
    }

    @Test
    void privateSearchUploadAndListRejectUnknownUserBeforeCallingQdrant() {
        var client = mock(QdrantClient.class);
        var vectorStore = mock(VectorStore.class);
        var users = mock(UserRepository.class);
        when(users.findById("missing")).thenReturn(Optional.empty());
        var service = new InternalKnowledgeService(vectorStore, client, new QdrantVectorStoreProperties(),
                new UserService(users, mock(PasswordEncoder.class)));

        assertThrows(BusinessException.class, () -> service.searchFromUserKb("network", "missing"));
        assertThrows(BusinessException.class, () -> service.userIndexMarkdown(markdown(), "missing"));
        assertThrows(BusinessException.class, () -> service.listUserDocuments("missing"));
        verifyNoInteractions(client, vectorStore);
    }

    @Test
    void listPublicDocumentsCountsChunksAcrossPagesWithoutReadingContentOrVectors() {
        var client = mock(QdrantClient.class);
        var vectors = mock(VectorStore.class);
        var users = mock(UserService.class);
        var properties = new QdrantVectorStoreProperties();
        properties.setCollectionName("internal-knowledge");
        var service = new InternalKnowledgeService(vectors, client, properties, users);
        var nextOffset = PointId.newBuilder().setNum(10).build();
        when(client.scrollAsync(any(ScrollPoints.class))).thenReturn(
                Futures.immediateFuture(ScrollResponse.newBuilder()
                        .addResult(sourcePoint("z.md"))
                        .addResult(sourcePoint("a.md"))
                        .setNextPageOffset(nextOffset)
                        .build()),
                Futures.immediateFuture(ScrollResponse.newBuilder()
                        .addResult(sourcePoint("z.md"))
                        .addResult(RetrievedPoint.getDefaultInstance())
                        .build()));

        assertEquals(List.of(new KnowledgeDocumentSummary("a.md", 1, "public"),
                new KnowledgeDocumentSummary("z.md", 2, "public")), service.listPublicDocuments());

        var requests = ArgumentCaptor.forClass(ScrollPoints.class);
        verify(client, times(2)).scrollAsync(requests.capture());
        assertFalse(requests.getAllValues().getFirst().hasOffset());
        assertEquals(nextOffset, requests.getAllValues().getLast().getOffset());
        for (var request : requests.getAllValues()) {
            assertEquals("internal-knowledge", request.getCollectionName());
            assertEquals(documentScope("public", "public"), request.getFilter());
            assertEquals(List.of("source"), request.getWithPayload().getInclude().getFieldsList());
            assertFalse(request.getWithVectors().getEnable());
        }
        verifyNoInteractions(vectors, users);
    }

    @Test
    void listUserDocumentsUsesExactPrivateOwnerAndReturnsAnEmptyListWhenThereAreNoChunks() {
        var client = mock(QdrantClient.class);
        var users = mock(UserService.class);
        var service = new InternalKnowledgeService(mock(VectorStore.class), client,
                new QdrantVectorStoreProperties(), users);
        when(client.scrollAsync(any(ScrollPoints.class))).thenReturn(
                Futures.immediateFuture(ScrollResponse.newBuilder().addResult(sourcePoint("notes.md")).build()),
                Futures.immediateFuture(ScrollResponse.getDefaultInstance()));

        assertEquals(List.of(new KnowledgeDocumentSummary("notes.md", 1, "user-a")),
                service.listUserDocuments("user-a"));
        assertTrue(service.listUserDocuments("user-b").isEmpty());

        var requests = ArgumentCaptor.forClass(ScrollPoints.class);
        verify(client, times(2)).scrollAsync(requests.capture());
        assertEquals(documentScope("private", "user-a"), requests.getAllValues().getFirst().getFilter());
        assertEquals(documentScope("private", "user-b"), requests.getAllValues().getLast().getFilter());
        verify(users).validateUser("user-a");
        verify(users).validateUser("user-b");
    }

    @Test
    void replacingSameNamedPrivateDocumentsUsesEachOwnersScope() {
        var client = mock(QdrantClient.class);
        var vectorStore = mock(VectorStore.class);
        var users = mock(UserService.class);
        var service = new InternalKnowledgeService(vectorStore, client, new QdrantVectorStoreProperties(), users);
        var oldA = UUID.randomUUID().toString();
        var oldB = UUID.randomUUID().toString();
        when(client.scrollAsync(any(ScrollPoints.class))).thenReturn(
                Futures.immediateFuture(ScrollResponse.newBuilder()
                        .addResult(RetrievedPoint.newBuilder().setId(pointId(oldA))).build()),
                Futures.immediateFuture(ScrollResponse.newBuilder()
                        .addResult(RetrievedPoint.newBuilder().setId(pointId(oldB))).build()));

        service.userIndexMarkdown(markdown(), "user-a");
        service.userIndexMarkdown(markdown(), "user-b");

        verify(users).validateUser("user-a");
        verify(users).validateUser("user-b");
        var requests = ArgumentCaptor.forClass(ScrollPoints.class);
        verify(client, times(2)).scrollAsync(requests.capture());
        var writes = ArgumentCaptor.<List<Document>>captor();
        var deletes = ArgumentCaptor.<List<String>>captor();
        verify(vectorStore, times(2)).add(writes.capture());
        verify(vectorStore, times(2)).delete(deletes.capture());
        var ownerIds = List.of("user-a", "user-b");
        for (int i = 0; i < ownerIds.size(); i++) {
            String ownerId = ownerIds.get(i);
            assertEquals(Filter.newBuilder()
                            .addMust(matchKeyword("source", "network.md"))
                            .addMust(matchKeyword("knowledge_type", "private"))
                            .addMust(matchKeyword("owner_id", ownerId))
                            .build(),
                    requests.getAllValues().get(i).getFilter());
            var chunks = writes.getAllValues().get(i);
            assertEquals(2, chunks.size());
            for (var chunk : chunks) {
                assertEquals("network.md", chunk.getMetadata().get("source"));
                assertEquals("private", chunk.getMetadata().get("knowledge_type"));
                assertEquals(ownerId, chunk.getMetadata().get("owner_id"));
            }
        }
        assertEquals(List.of(List.of(oldA), List.of(oldB)), deletes.getAllValues());
    }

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
        var service = new InternalKnowledgeService(mock(VectorStore.class), client, properties, mock(UserService.class));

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

    private static Filter scope(String type, String ownerId) {
        return Filter.newBuilder()
                .addMust(filter(Filter.newBuilder().addMust(matchKeyword("knowledge_type", type)).build()))
                .addMust(filter(Filter.newBuilder().addMust(matchKeyword("owner_id", ownerId)).build()))
                .build();
    }

    private static Filter documentScope(String type, String ownerId) {
        return Filter.newBuilder()
                .addMust(matchKeyword("knowledge_type", type))
                .addMust(matchKeyword("owner_id", ownerId))
                .build();
    }

    private static RetrievedPoint sourcePoint(String filename) {
        return RetrievedPoint.newBuilder().putPayload("source", ValueFactory.value(filename)).build();
    }

    private static MockMultipartFile markdown() {
        return new MockMultipartFile("file", "network.md", "text/markdown",
                "## DNS\n域名解析\n\n## TCP\n传输协议\n".getBytes(StandardCharsets.UTF_8));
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
