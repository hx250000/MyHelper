package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.response.DebugSnapshot;
import com.inshot.hx.myhelper.dto.response.KnowledgeDocumentSummary;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexResult;
import com.inshot.hx.myhelper.entity.KnowledgeMetadata;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.WithPayloadSelectorFactory;
import io.qdrant.client.WithVectorsSelectorFactory;
import io.qdrant.client.grpc.Common.Filter;
import io.qdrant.client.grpc.Common.PointId;
import io.qdrant.client.grpc.JsonWithInt.Value;
import io.qdrant.client.grpc.Points.RetrievedPoint;
import io.qdrant.client.grpc.Points.ScrollPoints;
import io.qdrant.client.grpc.Points.ScrollResponse;
import io.qdrant.client.grpc.Common.Condition;
import io.qdrant.client.grpc.Common.IsNullCondition;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.TextReader;
import org.springframework.ai.transformer.splitter.TextSplitter;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

import static io.qdrant.client.ConditionFactory.matchKeyword;

/** 读取上传的 Markdown 文档并将其切分成块索引到配置的向量存储中。 */
@Slf4j
@Service
@ConditionalOnProperty(prefix = "myhelper.knowledge", name = "enabled", havingValue = "true")
public class InternalKnowledgeService {
    private static final long MAX_DOCUMENT_BYTES = 4L * 1024 * 1024;
    private static final int QDRANT_SCROLL_PAGE_SIZE = 256;
    private static final String PUBLIC_OWNER_ID = "public";
    static final String SOURCE_METADATA = "source";
    static final int TOP_K = 5;
    static final double SIMILARITY_THRESHOLD = 0.6;

    private final VectorStore vectorStore;
    private final QdrantClient qdrantClient;
    private final String collectionName;
    private final String contentFieldName;

    private final UserService userService;

    private static final Pattern SECTION_START =
            Pattern.compile("(?m)^(?= {0,3}##[ \\t]+\\S)");
    private static final Pattern SECTION_TITLE = Pattern.compile("^ {0,3}##[ \\t]+(\\S.*)$");

    private static final TextSplitter TEXT_SPLITTER = new TextSplitter() {
        @Override
        protected @NonNull List<String> splitText(@NonNull String text) {
            var first = SECTION_START.matcher(text);
            if (!first.find()) {
                return text.isBlank() ? List.of() : List.of(text.strip());
            }

            // 跳过第一个词条前的文档简介，每块保留自己的标题和正文。
            return Arrays.stream(SECTION_START.split(text.substring(first.start())))
                    .map(String::strip)
                    .toList();
        }
    };

    public InternalKnowledgeService(VectorStore vectorStore, QdrantClient qdrantClient,
                                    QdrantVectorStoreProperties qdrantProperties, UserService userService) {
        this.vectorStore = vectorStore;
        this.qdrantClient = qdrantClient;
        this.collectionName = qdrantProperties.getCollectionName();
        this.contentFieldName = qdrantProperties.getContentFieldName();
        this.userService = userService;
    }

    public synchronized KnowledgeIndexResult publicIndexMarkdown(MultipartFile file) {
        return indexMarkdown(file, KnowledgeMetadata.PUBLIC, PUBLIC_OWNER_ID);
    }

    public synchronized KnowledgeIndexResult userIndexMarkdown(MultipartFile file, String userId) {
        userService.validateUser(userId);
        return indexMarkdown(file, KnowledgeMetadata.PRIVATE, userId);
    }

    // 索引 Markdown 文件，上传同名文件时删除旧索引
    public synchronized KnowledgeIndexResult indexMarkdown(MultipartFile file, String type, String owner) {
        var markdown = parseMarkdown(file, type, owner);
        String source = markdown.filename();
        List<Document> chunks = markdown.chunks();

        // 查询旧版本的 Chunk ID
        List<String> oldIds;
        try {
            oldIds = getDocumentPointIds(source, type, owner);
        } catch (RuntimeException exception) {
            log.warn("查询旧文档索引失败：source={}", source, exception);
            throw new BusinessException(
                    ResultCode.AI_UNAVAILABLE,
                    "查询原有文档索引失败，请稍后重试"
            );
        }
        // 获取本次新 Chunk 的 ID
        List<String> newIds = chunks.stream()
                .map(Document::getId)
                .toList();

        // 先写入新版本
        try {
            vectorStore.add(chunks);
        } catch (RuntimeException exception) {
            log.warn(
                    "索引上传文档失败：source={}, chunkCount={}, exceptionType={}",
                    source, chunks.size(), exception.getClass().getName(), exception
            );
            // 写入失败，尽力清理本次新数据
            vectorStore.delete(newIds);
            throw new BusinessException(
                    ResultCode.AI_UNAVAILABLE,
                    "文档索引失败，请检查 embedding 服务和向量数据库配置后重试"
            );
        }
        // 删除旧版本
        if (!oldIds.isEmpty()) {
            vectorStore.delete(oldIds);
        }

        return new KnowledgeIndexResult(null, source, chunks.size());
    }

    public String publicDeleteDocument(String source) {
        return deleteDocument(source, KnowledgeMetadata.PUBLIC, PUBLIC_OWNER_ID);
    }

    public String userDeleteDocument(String source, String userId) {
        return deleteDocument(source, KnowledgeMetadata.PRIVATE, userId);
    }

    public synchronized String deleteDocument(String source, String type, String owner) {
        List<String> ids = getDocumentPointIds(source, type, owner);
        if (!ids.isEmpty()) {
            try {
                vectorStore.delete(ids);
            } catch (Exception e) {
                log.error("删除失败，{}", e.getMessage(), e);
                throw e;
            }
        }
        return source;
    }

    /** 内存与数据库上传共用同一份切片规则，并保留不参与切片的原文。 */
    static ParsedMarkdown parseMarkdown(MultipartFile file, String type, String owner) {
        //检查文件名和文件大小
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "请上传非空 Markdown 文档");
        }
        if (file.getSize() > MAX_DOCUMENT_BYTES) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "Markdown 文档不能超过 4 MB");
        }

        String source = getMarkdownFilename(file.getOriginalFilename());
        // 读取文件内容并创建带 source 元数据的 Document，reader需通过 ByteArrayResource 包装
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException exception) {
            log.warn("读取上传文档失败：source={}, exceptionType={}", source, exception.getClass().getName());
            throw new BusinessException(ResultCode.BAD_REQUEST, "无法读取上传的 Markdown 文档");
        }

        var resource = new ByteArrayResource(content) {
            @Override
            public String getFilename() {
                return source;
            }
        };
        var reader = new TextReader(resource);
        reader.getCustomMetadata().put(SOURCE_METADATA, source);
        reader.getCustomMetadata().put(
                KnowledgeMetadata.KNOWLEDGE_TYPE,
                type
        );

        reader.getCustomMetadata().put(
                KnowledgeMetadata.OWNER_ID,
                owner
        );
        Document original = reader.read().getFirst();
        List<Document> chunks = TEXT_SPLITTER.split(original);
        if (chunks.stream().noneMatch(document -> StringUtils.hasText(document.getText()))) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "Markdown 文档没有可索引的文本");
        }
        return new ParsedMarkdown(source, original.getText(), chunks);
    }

    static String sectionTitle(String text) {
        var heading = SECTION_TITLE.matcher(text.lines().findFirst().orElse(""));
        return heading.matches() ? heading.group(1).stripTrailing() : null;
    }

    private static String getMarkdownFilename(String originalFilename) {
        String filename = StringUtils.getFilename(originalFilename);
        if (filename == null || filename.isBlank()
                || !filename.toLowerCase(Locale.ROOT).endsWith(".md")) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "仅支持 .md 格式的 Markdown 文档");
        }
        return filename;
    }

    public List<Document> searchFromPublicKb(String query) {
        return search(query, KnowledgeMetadata.PUBLIC, PUBLIC_OWNER_ID);
    }

    /** 仅检索指定用户的私有切片；调用方负责提供已认证的用户 ID。 */
    public List<Document> searchFromUserKb(String query, String userId) {
        userService.validateUser(userId);
        return search(query, KnowledgeMetadata.PRIVATE, userId);
    }

    private List<Document> search(String query, String type, String ownerId) {
        if (!StringUtils.hasText(query)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "知识库查询内容不能为空");
        }
        var filters = new FilterExpressionBuilder();
        SearchRequest request = SearchRequest.builder()
                .query(query)
                .topK(TOP_K)
                .similarityThreshold(SIMILARITY_THRESHOLD)
                .filterExpression(filters.and(
                        filters.eq(KnowledgeMetadata.KNOWLEDGE_TYPE, type),
                        filters.eq(KnowledgeMetadata.OWNER_ID, ownerId)
                ).build())
                .build();
        return vectorStore.similaritySearch(request);
    }

    public List<KnowledgeDocumentSummary> listPublicDocuments() {
        return listDocuments(KnowledgeMetadata.PUBLIC, PUBLIC_OWNER_ID);
    }

    public List<KnowledgeDocumentSummary> listUserDocuments(String userId) {
        userService.validateUser(userId);
        return listDocuments(KnowledgeMetadata.PRIVATE, userId);
    }

    private synchronized List<KnowledgeDocumentSummary> listDocuments(String type, String ownerId) {
        var filter = Filter.newBuilder()
                .addMust(matchKeyword(KnowledgeMetadata.KNOWLEDGE_TYPE, type))
                .addMust(matchKeyword(KnowledgeMetadata.OWNER_ID, ownerId))
                .build();
        var request = ScrollPoints.newBuilder()
                .setCollectionName(collectionName)
                .setFilter(filter)
                .setLimit(QDRANT_SCROLL_PAGE_SIZE)
                .setWithPayload(WithPayloadSelectorFactory.include(List.of(SOURCE_METADATA)))
                .setWithVectors(WithVectorsSelectorFactory.enable(false));

        var chunkCounts = new TreeMap<String, Integer>();
        var seenOffsets = new HashSet<PointId>();
        while (true) {
            ScrollResponse response = scroll(request.build());
            for (var point : response.getResultList()) {
                var source = point.getPayloadOrDefault(SOURCE_METADATA, Value.getDefaultInstance());
                if (source.hasStringValue() && StringUtils.hasText(source.getStringValue())) {
                    chunkCounts.merge(source.getStringValue(), 1, Integer::sum);
                }
            }
            if (!response.hasNextPageOffset()) break;

            var offset = response.getNextPageOffset();
            if (!seenOffsets.add(offset)) {
                throw new IllegalStateException("Qdrant scroll 返回了重复的分页游标");
            }
            request.setOffset(offset);
        }

        return chunkCounts.entrySet().stream()
                .map(entry -> new KnowledgeDocumentSummary(entry.getKey(), entry.getValue(), ownerId))
                .toList();
    }

    // 根据文档名查询chunk
    private List<String> getDocumentPointIds(
            String source,
            String type,
            String owner
    ) {
        var ids = new ArrayList<String>();
        PointId offset = null;
        var seenOffsets = new HashSet<PointId>();

        while (true) {
            var filterBuilder = Filter.newBuilder()
                    .addMust(matchKeyword(SOURCE_METADATA, source))
                    .addMust(matchKeyword(KnowledgeMetadata.KNOWLEDGE_TYPE, type));

            if (owner != null) {
                filterBuilder.addMust(
                        matchKeyword(KnowledgeMetadata.OWNER_ID, owner)
                );
            } else {
                filterBuilder.addMust(
                        Condition.newBuilder()
                                .setIsNull(IsNullCondition.newBuilder()
                                        .setKey(KnowledgeMetadata.OWNER_ID)
                                        .build())
                                .build()
                );
            }

            var request = ScrollPoints.newBuilder()
                    .setCollectionName(collectionName)
                    .setFilter(filterBuilder.build())
                    .setLimit(QDRANT_SCROLL_PAGE_SIZE)
                    .setWithPayload(WithPayloadSelectorFactory.enable(false))
                    .setWithVectors(WithVectorsSelectorFactory.enable(false));

            if (offset != null) {
                request.setOffset(offset);
            }

            ScrollResponse response = scroll(request.build());

            response.getResultList().stream()
                    .map(point -> pointId(point.getId()))
                    .forEach(ids::add);

            if (!response.hasNextPageOffset()) {
                break;
            }

            offset = response.getNextPageOffset();
            if (!seenOffsets.add(offset)) {
                throw new IllegalStateException("Qdrant scroll 返回了重复的分页游标");
            }
        }

        return ids;
    }

    record ParsedMarkdown(String filename, String original, List<Document> chunks) {
    }

    public synchronized DebugSnapshot getAllDocuments() {
        var documents = new ArrayList<IndexedDocument>();
        PointId offset = null;
        var seenOffsets = new HashSet<PointId>();
        while (true) {
            var request = ScrollPoints.newBuilder()
                    .setCollectionName(collectionName)
                    .setLimit(QDRANT_SCROLL_PAGE_SIZE)
                    .setWithPayload(WithPayloadSelectorFactory.enable(true))
                    .setWithVectors(WithVectorsSelectorFactory.enable(false));
            if (offset != null) request.setOffset(offset);

            ScrollResponse response = scroll(request.build());
            response.getResultList().stream().map(this::toIndexedDocument).forEach(documents::add);
            if (!response.hasNextPageOffset()) break;

            offset = response.getNextPageOffset();
            if (!seenOffsets.add(offset)) {
                throw new IllegalStateException("Qdrant scroll 返回了重复的分页游标");
            }
        }

        documents.sort(Comparator.comparing(IndexedDocument::source,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingInt(IndexedDocument::chunkIndex)
                .thenComparing(IndexedDocument::id));

        var idsBySource = new LinkedHashMap<String, List<String>>();
        var entries = new LinkedHashMap<String, DebugSnapshot.Entry>();
        for (IndexedDocument document : documents) {
            entries.put(document.id(), document.entry());
            if (document.source() != null && !document.source().isBlank()) {
                idsBySource.computeIfAbsent(document.source(), ignored -> new ArrayList<>()).add(document.id());
            }
        }
        idsBySource.replaceAll((source, ids) -> List.copyOf(ids));

        return new DebugSnapshot(Collections.unmodifiableMap(idsBySource), Collections.unmodifiableMap(entries));
    }

    private ScrollResponse scroll(ScrollPoints request) {
        try {
            return qdrantClient.scrollAsync(request).get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            log.warn("读取 Qdrant 分页数据时被中断，collection={}", collectionName, exception);
            throw new IllegalStateException("读取 Qdrant 分页数据时被中断", exception);
        } catch (java.util.concurrent.ExecutionException exception) {
            log.warn("读取 Qdrant 分页数据失败，collection={}", collectionName, exception.getCause());
            throw new IllegalStateException("读取 Qdrant 分页数据失败", exception.getCause());
        }
    }

    private IndexedDocument toIndexedDocument(RetrievedPoint point) {
        String id = pointId(point.getId());
        var metadata = new LinkedHashMap<String, Object>();
        String text = null;
        for (var payload : point.getPayloadMap().entrySet()) {
            Object value = toObject(payload.getValue());
            if (contentFieldName.equals(payload.getKey())) {
                if (value instanceof String content) text = content;
            } else {
                metadata.put(payload.getKey(), value);
            }
        }
        if (text == null) {
            throw new IllegalStateException("Qdrant point 缺少正文 payload，pointId=" + id);
        }

        String source = metadata.get(SOURCE_METADATA) instanceof String value ? value : null;
        int chunkIndex = metadata.get("chunk_index") instanceof Number value
                ? value.intValue() : Integer.MAX_VALUE;
        var entry = new DebugSnapshot.Entry(id, text, Collections.unmodifiableMap(metadata));
        return new IndexedDocument(source, chunkIndex, id, entry);
    }

    private static String pointId(PointId pointId) {
        if (pointId.hasUuid()) return pointId.getUuid();
        if (pointId.hasNum()) return Long.toString(pointId.getNum());
        throw new IllegalStateException("Qdrant point 缺少有效 ID");
    }

    private static Object toObject(Value value) {
        return switch (value.getKindCase()) {
            case STRING_VALUE -> value.getStringValue();
            case INTEGER_VALUE -> value.getIntegerValue();
            case DOUBLE_VALUE -> value.getDoubleValue();
            case BOOL_VALUE -> value.getBoolValue();
            case LIST_VALUE -> value.getListValue().getValuesList().stream()
                    .map(InternalKnowledgeService::toObject)
                    .toList();
            case STRUCT_VALUE -> {
                var fields = new LinkedHashMap<String, Object>();
                value.getStructValue().getFieldsMap()
                        .forEach((key, fieldValue) -> fields.put(key, toObject(fieldValue)));
                yield Collections.unmodifiableMap(fields);
            }
            case NULL_VALUE, KIND_NOT_SET -> null;
        };
    }

    private record IndexedDocument(String source, int chunkIndex, String id, DebugSnapshot.Entry entry) {
    }

}
