package com.inshot.hx.myhelper.controller;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.common.exception.GlobalExceptionHandler;
import com.inshot.hx.myhelper.dto.response.KnowledgeDocumentSummary;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexChunk;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexResult;
import com.inshot.hx.myhelper.service.InternalKnowledgeService;
import com.inshot.hx.myhelper.service.KnowledgeDebugExportService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class KnowledgeControllerTest {

    @Test
    void acceptsPersonalMultipartUploadAndDeleteWithExactFilename() throws Exception {
        var knowledge = mock(InternalKnowledgeService.class);
        String filename = "网络 & DNS+.md";
        var file = new MockMultipartFile("file", filename, "text/markdown", new byte[]{'#'});
        when(knowledge.userIndexMarkdown(file, "user-a"))
                .thenReturn(new KnowledgeIndexResult(null, filename, 2));
        when(knowledge.userDeleteDocument(filename, "user-a")).thenReturn(filename);
        var mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(knowledge,
                 mock(KnowledgeDebugExportService.class), false)).build();

        mvc.perform(multipart("/api/knowledge/my/documents").file(file).param("userId", "user-a"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":0,"data":{"source":"网络 & DNS+.md","chunkCount":2}}
                        """));
        mvc.perform(delete("/api/knowledge/my/delete").param("userId", "user-a").param("filename", filename))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":0,"data":"网络 & DNS+.md"}
                        """));
        mvc.perform(delete("/api/knowledge/my/delete").param("filename", filename))
                .andExpect(status().isBadRequest());
    }

    @Test
    void searchesPublicAndPersonalChunksThroughTheGlobalEndpoint() throws Exception {
        var knowledge = mock(InternalKnowledgeService.class);
        when(knowledge.searchFromGlobalKb("怎么配置？", "user-a")).thenReturn(List.of(
                new Document("个人配置", Map.of("knowledge_type", "private", "owner_id", "user-a")),
                new Document("公共指南", Map.of("knowledge_type", "public", "owner_id", "public"))));
        when(knowledge.searchFromGlobalKb("无匹配", "user-a")).thenReturn(List.of());
        var mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(knowledge,
                mock(KnowledgeDebugExportService.class), false)).build();
        String path = "/api/knowledge/search/global";

        mvc.perform(get(path).param("query", "怎么配置？").param("userId", "user-a"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"code":0,"data":[
                          {"text":"个人配置","metadata":{"knowledge_type":"private","owner_id":"user-a"}},
                          {"text":"公共指南","metadata":{"knowledge_type":"public","owner_id":"public"}}
                        ]}
                        """));
        mvc.perform(get(path).param("query", "无匹配").param("userId", "user-a"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":0,"data":[]}
                        """));
        mvc.perform(get(path).param("userId", "user-a")).andExpect(status().isBadRequest());
        mvc.perform(get(path).param("query", "怎么配置？")).andExpect(status().isBadRequest());
    }

    @Test
    void listsPublicAndPersonalDocumentSummaries() throws Exception {
        var knowledge = mock(InternalKnowledgeService.class);
        when(knowledge.listPublicDocuments()).thenReturn(
                List.of(new KnowledgeDocumentSummary("guide.md", 2, "public")));
        when(knowledge.listUserDocuments("user-a")).thenReturn(
                List.of(new KnowledgeDocumentSummary("notes.md", 3, "user-a")));
        var mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(knowledge,
                 mock(KnowledgeDebugExportService.class), false)).build();

        mvc.perform(get("/api/knowledge/public/documents"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":0,"message":"操作成功","data":[{"filename":"guide.md","chunkCount":2,"ownerId":"public"}]}
                        """, JsonCompareMode.STRICT));

        mvc.perform(get("/api/knowledge/my/documents").param("userId", "user-a"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":0,"message":"操作成功","data":[{"filename":"notes.md","chunkCount":3,"ownerId":"user-a"}]}
                        """, JsonCompareMode.STRICT));

        mvc.perform(get("/api/knowledge/my/documents"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void previewsExactFilenameWithNoCacheAndReturnsNotFoundForMissingDocument() throws Exception {
        var knowledge = mock(InternalKnowledgeService.class);
        String filename = "网络 & DNS+.md";
        when(knowledge.previewUserDocument("user-a", filename)).thenReturn(
                List.of(new KnowledgeIndexChunk("point-1", 0L, "## DNS"),
                        new KnowledgeIndexChunk("point-2", null, "旧片段")));
        when(knowledge.previewUserDocument("user-b", filename)).thenThrow(
                new BusinessException(ResultCode.NOT_FOUND, "该文档没有可预览的索引片段"));
        var mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(knowledge,
                        mock(KnowledgeDebugExportService.class), false))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String path = "/api/knowledge/my/documents/preview";

        mvc.perform(get(path).param("userId", "user-a").param("filename", filename))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"code":0,"message":"操作成功","data":[
                          {"id":"point-1","chunkIndex":0,"text":"## DNS"},
                          {"id":"point-2","chunkIndex":null,"text":"旧片段"}
                        ]}
                        """, JsonCompareMode.STRICT));

        mvc.perform(get(path).param("userId", "user-b").param("filename", filename))
                .andExpect(status().isNotFound());

        mvc.perform(get(path).param("userId", "user-a"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void previewsPublicDocumentWithoutUserIdAndReturnsNotFoundForMissingDocument() throws Exception {
        var knowledge = mock(InternalKnowledgeService.class);
        String filename = "网络 & DNS+.md";
        when(knowledge.previewPublicDocument(filename)).thenReturn(
                List.of(new KnowledgeIndexChunk("public-point", 0L, "## 公共指南")));
        when(knowledge.previewPublicDocument("missing.md")).thenThrow(
                new BusinessException(ResultCode.NOT_FOUND, "该文档没有可预览的索引片段"));
        var mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(knowledge,
                        mock(KnowledgeDebugExportService.class), false))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String path = "/api/knowledge/public/documents/preview";

        mvc.perform(get(path).param("filename", filename))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"code":0,"message":"操作成功","data":[
                          {"id":"public-point","chunkIndex":0,"text":"## 公共指南"}
                        ]}
                        """, JsonCompareMode.STRICT));

        mvc.perform(get(path).param("filename", "missing.md")).andExpect(status().isNotFound());
        mvc.perform(get(path)).andExpect(status().isBadRequest());
    }
}
