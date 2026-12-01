package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.entity.User;
import com.inshot.hx.myhelper.entity.enums.KnowledgeVisibility;
import com.inshot.hx.myhelper.repository.KnowledgeBaseRepository;
import com.inshot.hx.myhelper.repository.KnowledgeChunkRepository;
import com.inshot.hx.myhelper.repository.KnowledgeDocumentRepository;
import com.inshot.hx.myhelper.repository.UserRepository;
import com.inshot.hx.myhelper.service.KnowledgeStorageService.IndexedChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DataJpaTest(showSql = false, properties = {
        "spring.datasource.url=jdbc:h2:mem:persistent-knowledge;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true",
        "myhelper.knowledge.enabled=true",
        "myhelper.knowledge.embedding-index-version=1",
        "spring.ai.model.embedding=stub",
        "spring.ai.openai.embedding.base-url=https://embedding.test/v1",
        "spring.ai.openai.embedding.options.model=test-model"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({PersistentKnowledgeService.class, KnowledgeStorageService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PersistentKnowledgeServiceTest {

    @Autowired private PersistentKnowledgeService service;
    @Autowired private KnowledgeStorageService storage;
    @Autowired private UserRepository users;
    @Autowired private KnowledgeBaseRepository bases;
    @Autowired private KnowledgeDocumentRepository documents;
    @Autowired private KnowledgeChunkRepository chunks;
    @MockitoBean private EmbeddingModel embeddingModel;

    @BeforeEach
    void mockEmbedding() {
        when(embeddingModel.embed(anyList())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            List<String> texts = call.getArgument(0);
            return texts.stream().map(text -> text.contains("无关") ? new float[] {0, 1} : new float[] {1, 0}).toList();
        });
    }

    @Test
    void storesOriginalAndOrderedChunksAndDefaultsToPrivate() {
        String owner = createUser();
        String original = "简介不参与检索\n\n## 安装\n步骤\n\n## 配置\n参数\n";
        var result = service.indexMarkdown(owner, file(original));

        assertEquals(2, result.chunkCount());
        assertEquals(KnowledgeVisibility.PRIVATE, bases.findById(owner).orElseThrow().getVisibility());
        assertEquals(original, documents.findById(result.documentId()).orElseThrow().getMarkdown());
        verify(embeddingModel).embed(List.of("## 安装\n步骤", "## 配置\n参数"));

        var hits = service.search(owner, "问题");
        assertEquals(List.of("## 安装\n步骤", "## 配置\n参数"), hits.stream().map(Document::getText).toList());
        assertEquals("guide.md", hits.getFirst().getMetadata().get("source"));
        assertEquals("安装", hits.getFirst().getMetadata().get("section_title"));
        assertEquals(result.documentId(), hits.getFirst().getMetadata().get("document_id"));
    }

    @Test
    void onlyReturnsOtherUsersPublicLibraryWhenExplicitlySelected() {
        String alice = createUser();
        String bob = createUser();
        var aliceDoc = service.indexMarkdown(alice, file("## 私有\nAlice"));
        var bobDoc = service.indexMarkdown(bob, file("Bob 的全文"));

        assertNotEquals(aliceDoc.documentId(), bobDoc.documentId());
        assertTrue(service.search(bob, alice, "不应请求向量").isEmpty());
        verify(embeddingModel, never()).embed(List.of("不应请求向量"));
        var profile = documents.findById(aliceDoc.documentId()).orElseThrow().getEmbeddingProfile();
        assertTrue(chunks.findReadableChunks(bob, alice, profile).isEmpty());
        assertEquals(List.of("Bob 的全文"), texts(service.search(bob, "我的库")));

        service.setVisibility(alice, KnowledgeVisibility.PUBLIC);
        assertEquals(List.of("## 私有\nAlice"), texts(service.search(bob, alice, "公开库")));
        assertEquals(List.of("Bob 的全文"), texts(service.search(bob, "仍然只搜我的库")));
        service.setVisibility(alice, KnowledgeVisibility.PRIVATE);
        assertTrue(service.search(bob, alice, "已转私有").isEmpty());
        assertEquals(List.of("## 私有\nAlice"), texts(service.search(alice, "自己的私有库")));
    }

    @Test
    void rechecksVisibilityWhenItChangesDuringEmbedding() {
        String alice = createUser();
        String bob = createUser();
        service.indexMarkdown(alice, file("原文"));
        service.setVisibility(alice, KnowledgeVisibility.PUBLIC);
        when(embeddingModel.embed(List.of("进行中的查询"))).thenAnswer(call -> {
            service.setVisibility(alice, KnowledgeVisibility.PRIVATE);
            return List.of(new float[] {1, 0});
        });

        assertTrue(service.search(bob, alice, "进行中的查询").isEmpty());
    }

    @Test
    void replacesSameNameWithoutChangingDocumentIdOrPublicVisibility() {
        String owner = createUser();
        var first = service.indexMarkdown(owner, file("## A\n旧内容\n\n## B\n旧内容"));
        service.setVisibility(owner, KnowledgeVisibility.PUBLIC);

        var updated = service.indexMarkdown(owner, file("整篇新版"));

        assertEquals(first.documentId(), updated.documentId());
        assertEquals(1, updated.chunkCount());
        assertEquals("整篇新版", documents.findById(updated.documentId()).orElseThrow().getMarkdown());
        assertEquals(KnowledgeVisibility.PUBLIC, bases.findById(owner).orElseThrow().getVisibility());
        var hits = service.search(owner, "查询");
        assertEquals(List.of("整篇新版"), texts(hits));
        assertFalse(hits.getFirst().getMetadata().containsKey("section_title"));
    }

    @Test
    void preservesExistingContentWhenEmbeddingFails() {
        String owner = createUser();
        var first = service.indexMarkdown(owner, file("旧内容"));
        when(embeddingModel.embed(List.of("新版"))).thenReturn(List.of());

        var error = assertThrows(BusinessException.class, () -> service.indexMarkdown(owner, file("新版")));

        assertEquals(ResultCode.AI_UNAVAILABLE, error.getResultCode());
        assertEquals("旧内容", documents.findById(first.documentId()).orElseThrow().getMarkdown());
        assertEquals(List.of("旧内容"), texts(service.search(owner, "查询")));
    }

    @Test
    void rollsBackOldChunkDeletionWhenTheNewWriteFails() {
        String owner = createUser();
        var first = service.indexMarkdown(owner, file("旧内容"));
        var original = documents.findById(first.documentId()).orElseThrow();
        byte[] vector = ByteBuffer.allocate(2 * Float.BYTES).putFloat(1).putFloat(0).array();
        var chunk = new IndexedChunk(1, null, "新版", vector);

        assertThrows(DataIntegrityViolationException.class, () -> storage.replaceDocument(owner, "guide.md", "新版",
                original.getEmbeddingProfile(), List.of(chunk, chunk)));

        assertEquals("旧内容", documents.findById(first.documentId()).orElseThrow().getMarkdown());
        assertEquals(List.of("旧内容"), texts(service.search(owner, "查询")));
    }

    @Test
    void appliesScoreThresholdTopKAndEmbeddingProfile() {
        String owner = createUser();
        String topChunks = IntStream.rangeClosed(1, 6).mapToObj(i -> "## 匹配 " + i)
                .collect(Collectors.joining("\n"));
        service.indexMarkdown(owner, file("## 无关\n" + topChunks));

        assertEquals(IntStream.rangeClosed(1, 5).mapToObj(i -> "## 匹配 " + i).toList(),
                texts(service.search(owner, "问题")));
        var upgraded = new PersistentKnowledgeService(storage, embeddingModel, "stub",
                "https://embedding.test/v1", "test-model", "2");
        assertTrue(upgraded.search(owner, "问题").isEmpty());
    }

    @Test
    void keepsScoresAtOrAboveTheThresholdWithoutRounding() {
        String owner = createUser();
        var sections = List.of("## 略低", "## 正好", "## 略高");
        when(embeddingModel.embed(sections)).thenReturn(List.of(
                new float[] {Math.nextDown(3.0f), 4}, new float[] {3, 4}, new float[] {Math.nextUp(3.0f), 4}));
        service.indexMarkdown(owner, file(String.join("\n", sections)));

        var hits = service.search(owner, "问题");

        assertEquals(List.of("## 略高", "## 正好"), texts(hits));
        assertTrue(hits.getFirst().getScore() > 0.6);
        assertEquals(0.6, hits.getLast().getScore().doubleValue());
    }

    @Test
    void skipsUnusableStoredVectorsWithoutInterruptingSearch() {
        String owner = createUser();
        var first = service.indexMarkdown(owner, file("旧内容"));
        var profile = documents.findById(first.documentId()).orElseThrow().getEmbeddingProfile();
        storage.replaceDocument(owner, "guide.md", "原文", profile, List.of(
                new IndexedChunk(1, null, "维度错误", vectorBytes(1)),
                new IndexedChunk(2, null, "零向量", vectorBytes(0, 0)),
                new IndexedChunk(3, null, "非有限值", vectorBytes(Float.NaN, Float.POSITIVE_INFINITY)),
                new IndexedChunk(4, null, "范数下溢", vectorBytes(Float.MIN_VALUE, 0)),
                new IndexedChunk(5, null, "范数溢出", vectorBytes(Float.MAX_VALUE, Float.MAX_VALUE)),
                new IndexedChunk(6, null, "有效", vectorBytes(1, 0))));

        assertEquals(List.of("有效"), texts(service.search(owner, "问题")));
    }

    private static byte[] vectorBytes(float... vector) {
        var bytes = ByteBuffer.allocate(vector.length * Float.BYTES);
        bytes.asFloatBuffer().put(vector);
        return bytes.array();
    }

    private String createUser() {
        String id = UUID.randomUUID().toString().substring(0, 16);
        users.saveAndFlush(new User(id, id));
        return id;
    }

    private static MockMultipartFile file(String markdown) {
        return new MockMultipartFile("file", "guide.md", "text/markdown", markdown.getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> texts(List<Document> hits) {
        return hits.stream().map(Document::getText).toList();
    }
}
