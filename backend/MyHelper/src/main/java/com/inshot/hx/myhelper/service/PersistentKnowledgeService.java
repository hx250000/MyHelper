package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexResult;
import com.inshot.hx.myhelper.entity.KnowledgeMetadata;
import com.inshot.hx.myhelper.entity.enums.KnowledgeVisibility;
import com.inshot.hx.myhelper.repository.KnowledgeChunkRepository.ReadableChunk;
import com.inshot.hx.myhelper.service.KnowledgeStorageService.IndexedChunk;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore.EmbeddingMath;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/** 用户知识库：数据库是数据源，不读写旧的共享内存索引。 */
@Slf4j
@Service
@ConditionalOnProperty(prefix = "myhelper.knowledge", name = "enabled", havingValue = "true")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class PersistentKnowledgeService {

    private static final int EMBEDDING_BATCH_SIZE = 64;
    private static final int MAX_VECTOR_DIMENSIONS = 65_535 / Float.BYTES; // MySQL BLOB

    private final KnowledgeStorageService storage;
    private final EmbeddingModel embeddingModel;
    private final String embeddingNamespace;

    public PersistentKnowledgeService(KnowledgeStorageService storage, EmbeddingModel embeddingModel,
                                      @Value("${spring.ai.model.embedding:none}") String provider,
                                      @Value("${spring.ai.openai.embedding.base-url:${spring.ai.openai.base-url:}}")
                                      String configuredBaseUrl,
                                      @Value("${spring.ai.openai.embedding.options.model:}") String configuredModel,
                                      @Value("${myhelper.knowledge.embedding-index-version:1}") String indexVersion) {
        this.storage = storage;
        this.embeddingModel = embeddingModel;
        String baseUrl = configuredBaseUrl;
        String model = configuredModel;
        if (embeddingModel instanceof OpenAiEmbeddingModel openAi) {
            var options = openAi.getOptions();
            if (options.getBaseUrl() != null && !options.getBaseUrl().isBlank()) baseUrl = options.getBaseUrl();
            if (options.getModel() != null && !options.getModel().isBlank()) model = options.getModel();
        }
        this.embeddingNamespace = String.join("\0", "knowledge-chunk", provider, baseUrl, model, indexVersion);
    }

    // 索引 Markdown 文件
    public KnowledgeIndexResult indexMarkdown(String userId, MultipartFile file) {
        validateUserId(userId);
        storage.requireUser(userId);
        var markdown = InternalKnowledgeService.parseMarkdown(file, KnowledgeMetadata.PRIVATE,userId);
        if (markdown.filename().codePointCount(0, markdown.filename().length()) > 255) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "Markdown 文件名不能超过 255 个字符");
        }

        var texts = markdown.chunks().stream().map(Document::getText).toList();// 获取文本内容
        var vectors = embed(texts);// 计算向量
        // 将文本和向量打包成 IndexedChunk
        List<IndexedChunk> indexed = new ArrayList<IndexedChunk>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            var vector = vectors.get(i);
            var bytes = ByteBuffer.allocate(vector.length * Float.BYTES);
            bytes.asFloatBuffer().put(vector);
            indexed.add(new IndexedChunk(i + 1, InternalKnowledgeService.sectionTitle(text), text, bytes.array()));
        }
        return storage.replaceDocument(userId, markdown.filename(), markdown.original(),
                profile(vectors.getFirst().length), indexed);
    }

    /** 默认只检索自己的库，不自动合并其他用户的公开库。 */
    public List<Document> search(String requesterId, String query) {
        return search(requesterId, requesterId, query);
    }

    /** 指定其他用户的库时，只能检索公开库；不可见和不存在均返回无匹配。 */
    public List<Document> search(String requesterId, String ownerId, String query) {
        validateUserId(requesterId);
        validateUserId(ownerId);
        if (query == null || query.isBlank()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "知识库查询内容不能为空");
        }
        storage.requireUser(requesterId);
        if (!storage.hasReadableBase(requesterId, ownerId)) return List.of();

        // 计算查询向量、检索可读块、计算相似度、排序、截断、转换为 Document。
        float[] queryVector = embed(List.of(query)).getFirst();
        return storage.findReadableChunks(requesterId, ownerId, profile(queryVector.length)).stream()
                .map(chunk -> new RankedChunk(chunk, similarity(queryVector, chunk.getEmbedding())))
                .filter(hit -> hit.score() >= InternalKnowledgeService.SIMILARITY_THRESHOLD)
                .sorted(Comparator.comparingDouble(RankedChunk::score).reversed()
                        .thenComparing(hit -> hit.chunk().getId()))
                .limit(InternalKnowledgeService.TOP_K)
                .map(RankedChunk::toDocument)
                .toList();
    }

    /** userId 暂由调用方声明；这不是登录校验。 */
    public void setVisibility(String userId, KnowledgeVisibility visibility) {
        validateUserId(userId);
        if (visibility == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "知识库可见性不能为空");
        }
        storage.updateVisibility(userId, visibility);
    }

    public List<String> findMyDocuments(String userId){
        validateUserId(userId);
        return storage.myDocuments(userId);
    }

    /** TODO */
    public void deleteMyDocuments(String userId, String fileName){

    }

    // 计算向量、生成 profile、计算相似度等逻辑，确保向量有效性和维度一致性。
    private List<float[]> embed(List<String> texts) {
        var vectors = new ArrayList<float[]>(texts.size());
        int dimensions = 0;
        try {
            for (int from = 0; from < texts.size(); from += EMBEDDING_BATCH_SIZE) {
                var batch = texts.subList(from, Math.min(from + EMBEDDING_BATCH_SIZE, texts.size()));
                // 调用 embedding 模型计算向量
                var embedded = embeddingModel.embed(batch);
                if (embedded.size() != batch.size()) {
                    throw new IllegalStateException("向量数量与输入不一致");
                }
                for (float[] vector : embedded) {
                    if (!isUsable(vector) || (dimensions != 0 && dimensions != vector.length)) {
                        throw new IllegalStateException("向量无效或维度不一致");
                    }
                    dimensions = vector.length;
                    vectors.add(vector);
                }
            }
        } catch (RuntimeException exception) {
            log.warn("知识库向量生成失败：inputCount={}, exceptionType={}", texts.size(),
                    exception.getClass().getSimpleName());
            throw new BusinessException(ResultCode.AI_UNAVAILABLE, "知识库向量生成失败，请检查 embedding 服务配置后重试");
        }
        return vectors;
    }

    private String profile(int dimensions) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (embeddingNamespace + "\0" + dimensions).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private static boolean isUsable(float[] vector) {
        if (vector == null || vector.length == 0 || vector.length > MAX_VECTOR_DIMENSIONS) return false;
        boolean nonZero = false;
        for (float entry : vector) {
            if (!Float.isFinite(entry)) return false;
            nonZero |= entry != 0;
        }
        return nonZero;
    }

    // 计算查询向量与存储向量的余弦相似度，返回 NaN 表示无法计算。
    private static double similarity(float[] query, byte[] bytes) {
        if (bytes == null || bytes.length != query.length * Float.BYTES) return Double.NaN;
        var stored = new float[query.length];
        ByteBuffer.wrap(bytes).asFloatBuffer().get(stored);
        if (!isUsable(stored)) return Double.NaN;

        try {
            double score = EmbeddingMath.cosineSimilarity(query, stored);
            return Double.isFinite(score) ? score : Double.NaN;
        } catch (IllegalArgumentException exception) {
            // 极小的非零向量也可能因 float 累加下溢而被判定为零范数。
            return Double.NaN;
        }
    }

    private static void validateUserId(String userId) {
        if (userId == null || userId.isBlank() || userId.length() > 16) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "用户 ID 必须为 1 到 16 个字符");
        }
    }

    private record RankedChunk(ReadableChunk chunk, double score) {
        Document toDocument() {
            var builder = Document.builder().id("knowledge-chunk-" + chunk.getId()).text(chunk.getContent())
                    .metadata(InternalKnowledgeService.SOURCE_METADATA, chunk.getFilename())
                    .metadata("document_id", chunk.getDocumentId()).score(score);
            if (chunk.getSectionTitle() != null) builder.metadata("section_title", chunk.getSectionTitle());
            return builder.build();
        }
    }
}
