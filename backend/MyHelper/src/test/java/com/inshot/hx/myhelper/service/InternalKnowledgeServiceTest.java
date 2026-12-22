package com.inshot.hx.myhelper.service;

import com.google.common.util.concurrent.Futures;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.response.KnowledgeDocumentSummary;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexChunk;
import com.inshot.hx.myhelper.repository.UserRepository;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.ValueFactory;
import io.qdrant.client.grpc.Common.Filter;
import io.qdrant.client.grpc.Common.PointId;
import io.qdrant.client.grpc.Points.RetrievedPoint;
import io.qdrant.client.grpc.Points.ScrollPoints;
import io.qdrant.client.grpc.Points.ScrollResponse;
import io.qdrant.client.grpc.Points.SearchPoints;
import io.qdrant.client.grpc.Points.UpdateResult;
import io.qdrant.client.grpc.Points.UpdateStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter.Expression;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreProperties;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.qdrant.client.ConditionFactory.filter;
import static io.qdrant.client.ConditionFactory.matchKeyword;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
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
    void globalSearchSendsOneQueryWithSeparatePublicAndPrivateScopesToQdrant() {
        var client = mock(QdrantClient.class);
        var embedding = mock(EmbeddingModel.class);
        when(embedding.embed("network")).thenReturn(new float[]{1.0f});
        when(client.searchAsync(any(SearchPoints.class))).thenReturn(Futures.immediateFuture(List.of()));

        var properties = new QdrantVectorStoreProperties();
        var vectorStore = QdrantVectorStore.builder(client, embedding)
                .collectionName(properties.getCollectionName())
                .build();
        var users = mock(UserService.class);
        var service = new InternalKnowledgeService(vectorStore, client, properties, users);

        assertThat(service.searchFromGlobalKb("network", "user-a")).isEmpty();

        verify(users).validateUser("user-a");
        verify(embedding).embed("network");
        var request = ArgumentCaptor.forClass(SearchPoints.class);
        verify(client).searchAsync(request.capture());
        var search = request.getValue();
        assertEquals(Filter.newBuilder()
                .addShould(filter(scope("public", "public")))
                .addShould(filter(scope("private", "user-a")))
                .build(), search.getFilter());
        assertEquals(5, search.getLimit());
        assertEquals(0.6f, search.getScoreThreshold());
    }

    @Test
    void searchRejectsBlankQueryBeforeCallingVectorStore() {
        var vectorStore = mock(VectorStore.class);
        var service = new InternalKnowledgeService(vectorStore, mock(QdrantClient.class),
                new QdrantVectorStoreProperties(), mock(UserService.class));

        assertThrows(BusinessException.class, () -> service.searchFromPublicKb(" "));
        assertThrows(BusinessException.class, () -> service.searchFromUserKb(" ", "user-a"));
        assertThrows(BusinessException.class, () -> service.searchFromGlobalKb(" ", "user-a"));
        assertThrows(BusinessException.class, () -> service.searchFromGlobalKb("network", " "));
        verifyNoInteractions(vectorStore);
    }

    @Test
    void privateOperationsRejectUnknownUserBeforeCallingQdrant() {
        var client = mock(QdrantClient.class);
        var vectorStore = mock(VectorStore.class);
        var users = mock(UserRepository.class);
        when(users.findById("missing")).thenReturn(Optional.empty());
        var service = new InternalKnowledgeService(vectorStore, client, new QdrantVectorStoreProperties(),
                new UserService(users, mock(PasswordEncoder.class)));

        assertThrows(BusinessException.class, () -> service.searchFromUserKb("network", "missing"));
        assertThrows(BusinessException.class, () -> service.searchFromGlobalKb("network", "missing"));
        assertThrows(BusinessException.class, () -> service.userIndexMarkdown(markdown(), "missing"));
        assertThrows(BusinessException.class, () -> service.listUserDocuments("missing"));
        assertThrows(BusinessException.class, () -> service.previewUserDocument("missing", "network.md"));
        assertThrows(BusinessException.class, () -> service.userDeleteDocument("network.md", "missing"));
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
    void previewUsesExactPrivateDocumentScopeAndReturnsOrderedChunksAcrossPages() {
        var client = mock(QdrantClient.class);
        var vectors = mock(VectorStore.class);
        var users = mock(UserService.class);
        var properties = new QdrantVectorStoreProperties();
        properties.setCollectionName("internal-knowledge");
        properties.setContentFieldName("doc_content");
        var service = new InternalKnowledgeService(vectors, client, properties, users);
        String firstId = UUID.randomUUID().toString();
        String secondId = UUID.randomUUID().toString();
        String legacyId = UUID.randomUUID().toString();
        String filename = "网络 & DNS+.md";
        when(client.scrollAsync(any(ScrollPoints.class))).thenReturn(
                Futures.immediateFuture(ScrollResponse.newBuilder()
                        .addResult(point(secondId, "## TCP\n传输协议", filename, 1))
                        .setNextPageOffset(pointId(secondId))
                        .build()),
                Futures.immediateFuture(ScrollResponse.newBuilder()
                        .addResult(point(legacyId, "未记录顺序", filename, 0).toBuilder().removePayload("chunk_index"))
                        .addResult(point(firstId, "## DNS\n域名解析", filename, 0))
                        .build()),
                Futures.immediateFuture(ScrollResponse.getDefaultInstance()));

        assertEquals(List.of(new KnowledgeIndexChunk(firstId, 0L, "## DNS\n域名解析"),
                new KnowledgeIndexChunk(secondId, 1L, "## TCP\n传输协议"),
                new KnowledgeIndexChunk(legacyId, null, "未记录顺序")), service.previewUserDocument("user-a", filename));
        assertEquals(ResultCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.previewUserDocument("user-b", filename)).getResultCode());
        assertEquals(ResultCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> service.previewUserDocument("user-a", " ")).getResultCode());

        var requests = ArgumentCaptor.forClass(ScrollPoints.class);
        verify(client, times(3)).scrollAsync(requests.capture());
        var pages = requests.getAllValues();
        assertFalse(pages.getFirst().hasOffset());
        assertEquals(pointId(secondId), pages.get(1).getOffset());
        for (int i = 0; i < pages.size(); i++) {
            var page = pages.get(i);
            assertEquals(documentScope("private", i < 2 ? "user-a" : "user-b").toBuilder()
                    .addMust(matchKeyword("source", filename)).build(), page.getFilter());
            assertEquals("internal-knowledge", page.getCollectionName());
            assertEquals(List.of("doc_content", "chunk_index"), page.getWithPayload().getInclude().getFieldsList());
            assertFalse(page.getWithVectors().getEnable());
        }
        verifyNoInteractions(vectors);
    }

    @Test
    void previewsSameNamedPublicAndPrivateDocumentsInTheirOwnScopes() {
        var client = mock(QdrantClient.class);
        var vectors = mock(VectorStore.class);
        var users = mock(UserService.class);
        var properties = new QdrantVectorStoreProperties();
        properties.setContentFieldName("doc_content");
        var service = new InternalKnowledgeService(vectors, client, properties, users);

        String filename = "网络 & DNS+.md";
        String publicId = UUID.randomUUID().toString();
        String privateId = UUID.randomUUID().toString();
        var publicFilter = documentScope("public", "public").toBuilder()
                .addMust(matchKeyword("source", filename)).build();
        var privateFilter = documentScope("private", "user-a").toBuilder()
                .addMust(matchKeyword("source", filename)).build();
        when(client.scrollAsync(any(ScrollPoints.class))).thenAnswer(invocation -> {
            ScrollPoints request = invocation.getArgument(0);
            var response = ScrollResponse.newBuilder();
            if (publicFilter.equals(request.getFilter())) {
                response.addResult(point(publicId, "公共指南", filename, 0));
            } else if (privateFilter.equals(request.getFilter())) {
                response.addResult(point(privateId, "个人笔记", filename, 0));
            }
            return Futures.immediateFuture(response.build());
        });

        assertEquals(List.of(new KnowledgeIndexChunk(publicId, 0L, "公共指南")),
                service.previewPublicDocument(filename));
        verifyNoInteractions(users);
        assertEquals(List.of(new KnowledgeIndexChunk(privateId, 0L, "个人笔记")),
                service.previewUserDocument("user-a", filename));
        verify(users).validateUser("user-a");
        verifyNoInteractions(vectors);
    }

    @Test
    void replacingSameNamedPrivateDocumentsUsesEachOwnersScope(CapturedOutput output) {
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
        var ownerIds = List.of("user-a", "user-b");
        var writeOrder = inOrder(vectorStore);
        for (int i = 0; i < ownerIds.size(); i++) {
            writeOrder.verify(vectorStore).add(writes.capture());
            writeOrder.verify(vectorStore).delete(deletes.capture());
        }
        verifyNoMoreInteractions(vectorStore);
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
            assertEquals(List.of(0, 1), chunks.stream().map(chunk -> chunk.getMetadata().get("chunk_index")).toList());
            for (var chunk : chunks) {
                assertEquals("network.md", chunk.getMetadata().get("source"));
                assertEquals("private", chunk.getMetadata().get("knowledge_type"));
                assertEquals(ownerId, chunk.getMetadata().get("owner_id"));
            }
        }
        assertEquals(List.of(List.of(oldA), List.of(oldB)), deletes.getAllValues());
        for (String ownerId : ownerIds) {
            assertThat(output.getAll()).contains("knowledge_document_upload result=replaced knowledgeType=private ownerId="
                    + ownerId + " filename=\"network.md\" chunkCount=2 replacedChunkCount=1");
        }
    }

    @Test
    void addsDocumentAndLogsOnlyIndexMetadata(CapturedOutput output) {
        var client = mock(QdrantClient.class);
        var vectors = mock(VectorStore.class);
        var service = new InternalKnowledgeService(vectors, client, new QdrantVectorStoreProperties(),
                mock(UserService.class));
        when(client.scrollAsync(any(ScrollPoints.class)))
                .thenReturn(Futures.immediateFuture(ScrollResponse.getDefaultInstance()));

        assertEquals(2, service.publicIndexMarkdown(markdown()).chunkCount());

        assertThat(output.getAll())
                .contains("knowledge_document_upload result=added knowledgeType=public ownerId=public"
                        + " filename=\"network.md\" chunkCount=2 replacedChunkCount=0")
                .doesNotContain("域名解析", "传输协议");
    }

    @Test
    void logsUploadWriteFailureWithoutLoggingUpstreamMessageOrSuccess(CapturedOutput output) {
        var client = mock(QdrantClient.class);
        var vectors = mock(VectorStore.class);
        var service = new InternalKnowledgeService(vectors, client, new QdrantVectorStoreProperties(),
                mock(UserService.class));
        when(client.scrollAsync(any(ScrollPoints.class)))
                .thenReturn(Futures.immediateFuture(ScrollResponse.getDefaultInstance()));
        doThrow(new IllegalStateException(new IllegalArgumentException("private-upstream-details")))
                .when(vectors).add(anyList());

        assertEquals(ResultCode.AI_UNAVAILABLE, assertThrows(BusinessException.class,
                () -> service.userIndexMarkdown(markdown(), "user-a")).getResultCode());
        assertThat(output.getAll())
                .contains("knowledge_document_upload result=failed stage=index_write knowledgeType=private ownerId=user-a"
                        + " filename=\"network.md\" chunkCount=2 exceptionType=java.lang.IllegalStateException"
                        + " rootCauseType=java.lang.IllegalArgumentException maxChunkChars=11")
                .doesNotContain("private-upstream-details", "域名解析", "传输协议", "result=added", "result=replaced");
    }

    @Test
    void deletesByExactFilenameAndScopeWithoutScrolling(CapturedOutput output) {
        var client = mock(QdrantClient.class);
        var users = mock(UserService.class);
        var properties = new QdrantVectorStoreProperties();
        properties.setCollectionName("internal-knowledge");
        var vectors = QdrantVectorStore.builder(client, mock(EmbeddingModel.class))
                .collectionName(properties.getCollectionName()).build();
        var service = new InternalKnowledgeService(vectors, client, properties, users);
        String filename = "网络 & DNS+.md";
        when(client.deleteAsync(eq("internal-knowledge"), any(Filter.class)))
                .thenReturn(Futures.immediateFuture(UpdateResult.newBuilder().setStatus(UpdateStatus.Completed).build()));

        assertEquals(filename, service.userDeleteDocument(filename, "user-a"));
        assertEquals(filename, service.userDeleteDocument(filename, "user-b"));
        assertEquals(filename, service.publicDeleteDocument(filename));

        verify(users).validateUser("user-a");
        verify(users).validateUser("user-b");
        var filters = ArgumentCaptor.forClass(Filter.class);
        verify(client, times(3)).deleteAsync(eq("internal-knowledge"), filters.capture());
        assertEquals(List.of(deleteScope("private", "user-a", filename), deleteScope("private", "user-b", filename),
                deleteScope("public", "public", filename)), filters.getAllValues());
        verifyNoMoreInteractions(client);
        assertThat(output.getAll()).contains(
                "knowledge_document_delete result=success knowledgeType=private ownerId=user-a filename=\"网络 & DNS+.md\"",
                "knowledge_document_delete result=success knowledgeType=private ownerId=user-b filename=\"网络 & DNS+.md\"",
                "knowledge_document_delete result=success knowledgeType=public ownerId=public filename=\"网络 & DNS+.md\"");
    }

    @Test
    void rejectsBlankFilenameBeforeDeleting() {
        var client = mock(QdrantClient.class);
        var vectors = mock(VectorStore.class);
        var service = new InternalKnowledgeService(vectors, client, new QdrantVectorStoreProperties(),
                mock(UserService.class));

        assertEquals(ResultCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> service.userDeleteDocument(" ", "user-a")).getResultCode());
        verifyNoInteractions(client, vectors);
    }

    @Test
    void logsDeleteFailureWithFilenameOnOneLineAndWithoutSuccess(CapturedOutput output) {
        var client = mock(QdrantClient.class);
        var vectors = mock(VectorStore.class);
        var service = new InternalKnowledgeService(vectors, client, new QdrantVectorStoreProperties(),
                mock(UserService.class));
        var failure = new IllegalStateException("private-upstream-details");
        doThrow(failure).when(vectors).delete(any(Expression.class));

        String filename = "line\nbreak\".md";
        assertEquals(failure, assertThrows(IllegalStateException.class,
                () -> service.userDeleteDocument(filename, "user-a")));
        assertThat(output.getAll())
                .contains("knowledge_document_delete result=failed stage=delete_chunks knowledgeType=private ownerId=user-a"
                        + " filename=\"line?break\\\".md\" exceptionType=java.lang.IllegalStateException")
                .doesNotContain(filename, "private-upstream-details", "result=success");
        verifyNoInteractions(client);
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

    private static Filter deleteScope(String type, String ownerId, String filename) {
        return Filter.newBuilder()
                .addMust(filter(scope(type, ownerId)))
                .addMust(filter(Filter.newBuilder().addMust(matchKeyword("source", filename)).build()))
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
