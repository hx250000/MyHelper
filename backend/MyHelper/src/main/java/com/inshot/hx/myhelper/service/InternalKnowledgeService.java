package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.response.DebugSnapshot;
import com.inshot.hx.myhelper.dto.response.KnowledgeDocumentSummary;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexChunk;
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
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder.Op;
import org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;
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
    private static final String CHUNK_INDEX_METADATA = "chunk_index";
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
    private static final Pattern LOG_CONTROL_CHARACTERS = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]");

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
        String logFilename = singleLineLogValue(source);
        String logOwner = singleLineLogValue(owner);
        List<Document> chunks = markdown.chunks();
        for (int i = 0; i < chunks.size(); i++) {
            chunks.get(i).getMetadata().put(CHUNK_INDEX_METADATA, i);
        }

        // 查询旧版本的 Chunk ID
        List<String> oldIds;
        try {
            oldIds = getDocumentPointIds(source, type, owner);
        } catch (RuntimeException exception) {
            log.warn("knowledge_document_upload result=failed stage=lookup_existing knowledgeType={} ownerId={} filename=\"{}\" exceptionType={}",
                    type, logOwner, logFilename, exception.getClass().getName());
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
                    "knowledge_document_upload result=failed stage=index_write knowledgeType={} ownerId={} filename=\"{}\" chunkCount={} exceptionType={}",
                    type, logOwner, logFilename, chunks.size(), exception.getClass().getName()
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
            try {
                vectorStore.delete(oldIds);
            } catch (RuntimeException exception) {
                log.warn("knowledge_document_upload result=failed stage=delete_previous knowledgeType={} ownerId={} filename=\"{}\" previousChunkCount={} exceptionType={}",
                        type, logOwner, logFilename, oldIds.size(), exception.getClass().getName());
                throw exception;
            }
        }

        log.info("knowledge_document_upload result={} knowledgeType={} ownerId={} filename=\"{}\" chunkCount={} replacedChunkCount={}",
                oldIds.isEmpty() ? "added" : "replaced", type, logOwner, logFilename, chunks.size(), oldIds.size());
        return new KnowledgeIndexResult(null, source, chunks.size());
    }

    public String publicDeleteDocument(String source) {
        return deleteDocument(source, KnowledgeMetadata.PUBLIC, PUBLIC_OWNER_ID);
    }

    public String userDeleteDocument(String source, String userId) {
        userService.validateUser(userId);
        return deleteDocument(source, KnowledgeMetadata.PRIVATE, userId);
    }

    public synchronized String deleteDocument(String source, String type, String owner) {
        if (!StringUtils.hasText(source)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文件名不能为空");
        }
        String logFilename = singleLineLogValue(source);
        String logOwner = singleLineLogValue(owner);
        List<String> ids;
        try {
            ids = getDocumentPointIds(source, type, owner);
        } catch (RuntimeException exception) {
            log.error("knowledge_document_delete result=failed stage=lookup knowledgeType={} ownerId={} filename=\"{}\" exceptionType={}",
                    type, logOwner, logFilename, exception.getClass().getName());
            throw exception;
        }
        if (!ids.isEmpty()) {
            try {
                vectorStore.delete(ids);
            } catch (RuntimeException exception) {
                log.error("knowledge_document_delete result=failed stage=delete_chunks knowledgeType={} ownerId={} filename=\"{}\" matchedChunkCount={} exceptionType={}",
                        type, logOwner, logFilename, ids.size(), exception.getClass().getName());
                throw exception;
            }
        }
        log.info("knowledge_document_delete result={} knowledgeType={} ownerId={} filename=\"{}\" deletedChunkCount={}",
                ids.isEmpty() ? "not_found" : "deleted", type, logOwner, logFilename, ids.size());
        return source;
    }

    private static String singleLineLogValue(String value) {
        return value == null ? null : LOG_CONTROL_CHARACTERS.matcher(value).replaceAll("?")
                .replace("\\", "\\\\").replace("\"", "\\\"");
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
            log.warn("读取上传文档失败：source={}, exceptionType={}",
                    singleLineLogValue(source), exception.getClass().getName());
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
        return search(query, searchScope(new FilterExpressionBuilder(), KnowledgeMetadata.PUBLIC, PUBLIC_OWNER_ID));
    }

    /** 仅检索指定用户的私有切片；调用方负责提供已认证的用户 ID。 */
    public List<Document> searchFromUserKb(String query, String userId) {
        userService.validateUser(userId);
        return search(query, searchScope(new FilterExpressionBuilder(), KnowledgeMetadata.PRIVATE, userId));
    }

    /** 一次检索对公库与指定用户的私库统一排序；用户存在校验不等于身份认证。 */
    public List<Document> searchFromGlobalKb(String query, String userId) {
        if (!StringUtils.hasText(userId)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "用户 ID 不能为空");
        }
        userService.validateUser(userId);
        var filters = new FilterExpressionBuilder();
        return search(query, filters.or(
                searchScope(filters, KnowledgeMetadata.PUBLIC, PUBLIC_OWNER_ID),
                searchScope(filters, KnowledgeMetadata.PRIVATE, userId)
        ));
    }

    private static Op searchScope(FilterExpressionBuilder filters, String type, String ownerId) {
        return filters.and(
                filters.eq(KnowledgeMetadata.KNOWLEDGE_TYPE, type),
                filters.eq(KnowledgeMetadata.OWNER_ID, ownerId)
        );
    }

    private List<Document> search(String query, Op scope) {
        if (!StringUtils.hasText(query)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "知识库查询内容不能为空");
        }
        SearchRequest request = SearchRequest.builder()
                .query(query)
                .topK(TOP_K)
                .similarityThreshold(SIMILARITY_THRESHOLD)
                .filterExpression(scope.build())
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

    public synchronized List<KnowledgeIndexChunk> previewUserDocument(String userId, String filename) {
        userService.validateUser(userId);
        if (!StringUtils.hasText(filename)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文件名不能为空");
        }

        var filter = documentScope(KnowledgeMetadata.PRIVATE, userId)
                .addMust(matchKeyword(SOURCE_METADATA, filename))
                .build();
        var request = scrollRequest(filter, List.of(contentFieldName, CHUNK_INDEX_METADATA));
        var chunks = new ArrayList<KnowledgeIndexChunk>();
        forEachPoint(request, point -> {
            String id = pointId(point.getId());
            var text = point.getPayloadOrDefault(contentFieldName, Value.getDefaultInstance());
            if (!text.hasStringValue()) {
                throw new IllegalStateException("Qdrant point 缺少正文 payload，pointId=" + id);
            }
            var index = point.getPayloadOrDefault(CHUNK_INDEX_METADATA, Value.getDefaultInstance());
            chunks.add(new KnowledgeIndexChunk(id, index.hasIntegerValue() ? index.getIntegerValue() : null,
                    text.getStringValue()));
        });
        if (chunks.isEmpty()) {
            throw new BusinessException(ResultCode.NOT_FOUND, "该文档没有可预览的索引片段");
        }
        chunks.sort(Comparator.comparing(KnowledgeIndexChunk::chunkIndex, Comparator.nullsLast(Long::compareTo))
                .thenComparing(KnowledgeIndexChunk::id));
        return chunks;
    }

    private synchronized List<KnowledgeDocumentSummary> listDocuments(String type, String ownerId) {
        var request = scrollRequest(documentScope(type, ownerId).build(), List.of(SOURCE_METADATA));
        var chunkCounts = new TreeMap<String, Integer>();
        forEachPoint(request, point -> {
            var source = point.getPayloadOrDefault(SOURCE_METADATA, Value.getDefaultInstance());
            if (source.hasStringValue() && StringUtils.hasText(source.getStringValue())) {
                chunkCounts.merge(source.getStringValue(), 1, Integer::sum);
            }
        });
        return chunkCounts.entrySet().stream()
                .map(entry -> new KnowledgeDocumentSummary(entry.getKey(), entry.getValue(), ownerId))
                .toList();
    }

    private static Filter.Builder documentScope(String type, String ownerId) {
        return Filter.newBuilder()
                .addMust(matchKeyword(KnowledgeMetadata.KNOWLEDGE_TYPE, type))
                .addMust(matchKeyword(KnowledgeMetadata.OWNER_ID, ownerId));
    }

    private ScrollPoints.Builder scrollRequest(Filter filter, List<String> payloadFields) {
        return ScrollPoints.newBuilder()
                .setCollectionName(collectionName)
                .setFilter(filter)
                .setLimit(QDRANT_SCROLL_PAGE_SIZE)
                .setWithPayload(WithPayloadSelectorFactory.include(payloadFields))
                .setWithVectors(WithVectorsSelectorFactory.enable(false));
    }

    private void forEachPoint(ScrollPoints.Builder request, Consumer<RetrievedPoint> consumer) {
        var seenOffsets = new HashSet<PointId>();
        while (true) {
            ScrollResponse response = scroll(request.build());
            response.getResultList().forEach(consumer);
            if (!response.hasNextPageOffset()) break;

            var offset = response.getNextPageOffset();
            if (!seenOffsets.add(offset)) {
                throw new IllegalStateException("Qdrant scroll 返回了重复的分页游标");
            }
            request.setOffset(offset);
        }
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
        int chunkIndex = metadata.get(CHUNK_INDEX_METADATA) instanceof Number value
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
