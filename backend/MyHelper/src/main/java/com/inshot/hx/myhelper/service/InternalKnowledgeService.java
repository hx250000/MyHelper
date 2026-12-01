package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.response.DebugSnapshot;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexResult;
import com.inshot.hx.myhelper.tools.InspectableSimpleVectorStore;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.TextReader;
import org.springframework.ai.transformer.splitter.TextSplitter;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/** Reads uploaded Markdown documents and indexes their chunks in the configured vector store. */
@Slf4j
@Service
@ConditionalOnProperty(prefix = "myhelper.knowledge", name = "enabled", havingValue = "true")
public class InternalKnowledgeService {
    private static final long MAX_DOCUMENT_BYTES = 4L * 1024 * 1024;
    static final String SOURCE_METADATA = "source";
    static final int TOP_K = 5;
    static final double SIMILARITY_THRESHOLD = 0.6;

    private final VectorStore vectorStore;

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

    /*
      索引 ID 映射：源文件名 -> 文档 ID 列表。用于在上传同名文件时删除旧索引。
        例如：
        {
            "1.md": [
                "id-001",
                "id-002",
                "id-003"
            ],

            "2.md": [
                "id-004",
                "id-005"
            ]
        }
     */
    private final Map<String, List<String>> indexedIdsBySource = new HashMap<>();

    public InternalKnowledgeService(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    // 索引 Markdown 文件，上传同名文件时删除旧索引
    public synchronized KnowledgeIndexResult indexMarkdown(MultipartFile file) {
        var markdown = parseMarkdown(file);
        String source = markdown.filename();
        List<Document> chunks = markdown.chunks();
        // 将新文档索引到向量存储，并删除同名旧文档
        List<String> newIds = chunks.stream().map(Document::getId).toList();
        List<String> oldIds = indexedIdsBySource.get(source);//source对应的旧索引ID列表
        try {
            vectorStore.add(chunks);//添加新文档
            if (oldIds != null) {
                vectorStore.delete(oldIds);//如果是同名文件，删除旧索引
            }
        } catch (RuntimeException exception) {
            try {
                vectorStore.delete(newIds);
            } catch (RuntimeException cleanupFailure) {
                exception.addSuppressed(cleanupFailure);
            }
            log.warn("索引上传文档失败：source={}, chunkCount={}, exceptionType={}， exception={}",
                    source, chunks.size(), exception.getClass().getName(), exception.getMessage());
            throw new BusinessException(ResultCode.AI_UNAVAILABLE, "文档索引失败，请检查 embedding 服务配置后重试");
        }
        indexedIdsBySource.put(source, newIds);
        return new KnowledgeIndexResult(null, source, chunks.size());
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

    record ParsedMarkdown(String filename, String original, List<Document> chunks) {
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

    public synchronized DebugSnapshot getAllDocuments() {
        if (!(vectorStore instanceof InspectableSimpleVectorStore store)) {
            throw new IllegalStateException("当前向量存储不支持直接查看内容");
        }
        return new DebugSnapshot(Map.copyOf(indexedIdsBySource), store.snapshot());
    }

}
