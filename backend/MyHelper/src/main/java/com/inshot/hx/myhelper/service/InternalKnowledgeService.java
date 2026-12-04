package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ApiResponse;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.response.DebugSnapshot;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexResult;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.WithPayloadSelectorFactory;
import io.qdrant.client.WithVectorsSelectorFactory;
import io.qdrant.client.grpc.Common.Filter;
import io.qdrant.client.grpc.Common.PointId;
import io.qdrant.client.grpc.JsonWithInt.Value;
import io.qdrant.client.grpc.Points.RetrievedPoint;
import io.qdrant.client.grpc.Points.ScrollPoints;
import io.qdrant.client.grpc.Points.ScrollResponse;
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
import org.springframework.transaction.annotation.Transactional;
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
    static final String SOURCE_METADATA = "source";
    static final int TOP_K = 5;
    static final double SIMILARITY_THRESHOLD = 0.6;

    private final VectorStore vectorStore;
    private final QdrantClient qdrantClient;
    private final String collectionName;
    private final String contentFieldName;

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
                                    QdrantVectorStoreProperties qdrantProperties) {
        this.vectorStore = vectorStore;
        this.qdrantClient = qdrantClient;
        this.collectionName = qdrantProperties.getCollectionName();
        this.contentFieldName = qdrantProperties.getContentFieldName();
    }

    // 索引 Markdown 文件，上传同名文件时删除旧索引
    public synchronized KnowledgeIndexResult indexMarkdown(MultipartFile file) {
        var markdown = parseMarkdown(file);
        String source = markdown.filename();
        List<Document> chunks = markdown.chunks();

        // 查询旧版本的 Chunk ID
        List<String> oldIds;
        try {
            oldIds = getDocumentPointIds(source);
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
            try {
                vectorStore.delete(newIds);
            } catch (RuntimeException cleanupException) {
                log.error(
                        "清理上传失败产生的新索引时发生异常：source={}, newIds={}",
                        source, newIds, cleanupException
                );
            }
            throw new BusinessException(
                    ResultCode.AI_UNAVAILABLE,
                    "文档索引失败，请检查 embedding 服务和向量数据库配置后重试"
            );
        }
        // 新版本写入成功，再删除旧版本
        if (!oldIds.isEmpty()) {
            try {
                vectorStore.delete(oldIds);
            } catch (RuntimeException exception) {
                // 新版本已经写入成功，旧版本清理失败不应再报告为上传失败
                log.warn(
                        "新文档索引已写入，但旧版本清理失败：source={}, oldChunkCount={}",
                        source, oldIds.size(), exception
                );
            }
        }

        return new KnowledgeIndexResult(null, source, chunks.size());
    }

    public String deleteDocument(String source) {
        var filter = new FilterExpressionBuilder()
                .eq(SOURCE_METADATA, source)
                .build();

        vectorStore.delete(filter);
        return source;
    }

    /** 内存与数据库上传共用同一份切片规则，并保留不参与切片的原文。 */
    static ParsedMarkdown parseMarkdown(MultipartFile file) {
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

    // 搜索知识库
    public List<Document> search(String query) {
        SearchRequest request = SearchRequest.builder()
                .query(query)
                .topK(TOP_K)
                .similarityThreshold(SIMILARITY_THRESHOLD)
                .build();
        return vectorStore.similaritySearch(request);
    }

    // 根据文档名查询chunk
    private List<String> getDocumentPointIds(String source) {
        var ids = new ArrayList<String>();
        PointId offset = null;
        var seenOffsets = new HashSet<PointId>();

        while (true) {
            var request = ScrollPoints.newBuilder()
                    .setCollectionName(collectionName)
                    .setFilter(Filter.newBuilder()
                            .addMust(matchKeyword(SOURCE_METADATA, source))
                            .build())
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
            log.warn("读取 Qdrant 调试快照时被中断，collection={}", collectionName, exception);
            throw new IllegalStateException("读取 Qdrant 调试快照时被中断", exception);
        } catch (java.util.concurrent.ExecutionException exception) {
            log.warn("读取 Qdrant 调试快照失败，collection={}", collectionName, exception.getCause());
            throw new IllegalStateException("读取 Qdrant 调试快照失败", exception.getCause());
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
