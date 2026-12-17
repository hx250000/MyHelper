package com.inshot.hx.myhelper.controller;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.config.SessionAuthConfig;
import com.inshot.hx.myhelper.dto.response.KnowledgeDocumentSummary;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexChunk;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexResult;
import com.inshot.hx.myhelper.service.InternalKnowledgeService;
import com.inshot.hx.myhelper.service.KnowledgeDebugExportService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static com.inshot.hx.myhelper.config.SessionAuthInterceptor.SESSION_USER_ID;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = KnowledgeController.class, properties = {
        "spring.config.import=",
        "myhelper.knowledge.enabled=true",
        "myhelper.knowledge.upload-enabled=true",
        "KNOWLEDGE_DEBUG_ENABLED=false"
})
@Import(SessionAuthConfig.class)
class KnowledgeControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private InternalKnowledgeService knowledge;

    @MockitoBean
    private KnowledgeDebugExportService debugExportService;

    @Test
    void acceptsPersonalMultipartUploadAndDeleteWithExactFilename() throws Exception {
        String filename = "网络 & DNS+.md";
        var file = new MockMultipartFile("file", filename, "text/markdown", new byte[]{'#'});
        when(knowledge.userIndexMarkdown(file, "user-a"))
                .thenReturn(new KnowledgeIndexResult(null, filename, 2));
        when(knowledge.userDeleteDocument(filename, "user-a")).thenReturn(filename);
        var session = sessionFor("user-a");
        mvc.perform(multipart("/api/knowledge/my/documents").file(file).session(session)
                        .header("X-Requested-With", "XMLHttpRequest").param("userId", "user-b"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":0,"data":{"source":"网络 & DNS+.md","chunkCount":2}}
                        """));
        mvc.perform(delete("/api/knowledge/my/delete").session(session)
                        .header("X-Requested-With", "XMLHttpRequest")
                        .param("userId", "user-b").param("filename", filename))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":0,"data":"网络 & DNS+.md"}
                        """));
        mvc.perform(delete("/api/knowledge/my/delete").session(session)
                        .header("X-Requested-With", "XMLHttpRequest"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void searchesPublicAndPersonalChunksThroughTheGlobalEndpoint() throws Exception {
        when(knowledge.searchFromGlobalKb("怎么配置？", "user-a")).thenReturn(List.of(
                new Document("个人配置", Map.of("knowledge_type", "private", "owner_id", "user-a")),
                new Document("公共指南", Map.of("knowledge_type", "public", "owner_id", "public"))));
        when(knowledge.searchFromGlobalKb("无匹配", "user-a")).thenReturn(List.of());
        String path = "/api/knowledge/search/global";
        var session = sessionFor("user-a");

        mvc.perform(get(path).session(session).param("query", "怎么配置？").param("userId", "user-b"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"code":0,"data":[
                          {"text":"个人配置","metadata":{"knowledge_type":"private","owner_id":"user-a"}},
                          {"text":"公共指南","metadata":{"knowledge_type":"public","owner_id":"public"}}
                        ]}
                        """));
        mvc.perform(get(path).session(session).param("query", "无匹配"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":0,"data":[]}
                        """));
        mvc.perform(get(path).session(session)).andExpect(status().isBadRequest());
    }

    @Test
    void listsPublicAndPersonalDocumentSummaries() throws Exception {
        when(knowledge.listPublicDocuments()).thenReturn(
                List.of(new KnowledgeDocumentSummary("guide.md", 2, "public")));
        when(knowledge.listUserDocuments("user-a")).thenReturn(
                List.of(new KnowledgeDocumentSummary("notes.md", 3, "user-a")));

        mvc.perform(get("/api/knowledge/public/documents"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":0,"message":"操作成功","data":[{"filename":"guide.md","chunkCount":2,"ownerId":"public"}]}
                        """, JsonCompareMode.STRICT));

        mvc.perform(get("/api/knowledge/my/documents").session(sessionFor("user-a")).param("userId", "user-b"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"code":0,"message":"操作成功","data":[{"filename":"notes.md","chunkCount":3,"ownerId":"user-a"}]}
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void previewsExactFilenameWithNoCacheAndReturnsNotFoundForMissingDocument() throws Exception {
        String filename = "网络 & DNS+.md";
        when(knowledge.previewUserDocument("user-a", filename)).thenReturn(
                List.of(new KnowledgeIndexChunk("point-1", 0L, "## DNS"),
                        new KnowledgeIndexChunk("point-2", null, "旧片段")));
        when(knowledge.previewUserDocument("user-b", filename)).thenThrow(
                new BusinessException(ResultCode.NOT_FOUND, "该文档没有可预览的索引片段"));
        String path = "/api/knowledge/my/documents/preview";

        mvc.perform(get(path).session(sessionFor("user-a")).param("filename", filename))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"code":0,"message":"操作成功","data":[
                          {"id":"point-1","chunkIndex":0,"text":"## DNS"},
                          {"id":"point-2","chunkIndex":null,"text":"旧片段"}
                        ]}
                        """, JsonCompareMode.STRICT));

        mvc.perform(get(path).session(sessionFor("user-b")).param("userId", "user-a").param("filename", filename))
                .andExpect(status().isNotFound());

        mvc.perform(get(path).session(sessionFor("user-a")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void previewsPublicDocumentWithoutUserIdAndReturnsNotFoundForMissingDocument() throws Exception {
        String filename = "网络 & DNS+.md";
        when(knowledge.previewPublicDocument(filename)).thenReturn(
                List.of(new KnowledgeIndexChunk("public-point", 0L, "## 公共指南")));
        when(knowledge.previewPublicDocument("missing.md")).thenThrow(
                new BusinessException(ResultCode.NOT_FOUND, "该文档没有可预览的索引片段"));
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

    @Test
    void searchesOnlyTheSessionUsersPersonalKnowledge() throws Exception {
        when(knowledge.searchFromUserKb("配置", "user-a"))
                .thenReturn(List.of(new Document("本人文档", Map.of("owner_id", "user-a"))));

        mvc.perform(get("/api/knowledge/search/my").session(sessionFor("user-a"))
                        .param("query", "配置").param("userId", "user-b"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].metadata.owner_id").value("user-a"));
    }

    @Test
    void rejectsAllPersonalKnowledgeRoutesWithoutASession() throws Exception {
        var file = new MockMultipartFile("file", "notes.md", "text/markdown", new byte[]{'#'});
        for (var request : List.of(
                get("/api/knowledge/my/documents"),
                get("/api/knowledge/my/documents/preview").param("filename", "notes.md"),
                get("/api/knowledge/search/my").param("query", "配置"),
                get("/api/knowledge/search/global").param("query", "配置"),
                multipart("/api/knowledge/my/documents").file(file).header("X-Requested-With", "XMLHttpRequest"),
                delete("/api/knowledge/my/delete").param("filename", "notes.md")
                        .header("X-Requested-With", "XMLHttpRequest"))) {
            mvc.perform(request.param("userId", "user-a"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().doesNotExist("Set-Cookie"))
                    .andExpect(jsonPath("$.code").value(ResultCode.UNAUTHORIZED.code()));
        }
        verifyNoInteractions(knowledge);
    }

    @Test
    void rejectsPersonalWritesWithoutProtectionOrFromAnotherOrigin() throws Exception {
        var session = sessionFor("user-a");
        var file = new MockMultipartFile("file", "notes.md", "text/markdown", new byte[]{'#'});
        mvc.perform(multipart("/api/knowledge/my/documents").file(file).session(session))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/knowledge/my/delete").session(session).param("filename", "notes.md")
                        .header("X-Requested-With", "XMLHttpRequest").header("Sec-Fetch-Site", "same-site"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(knowledge);
    }

    @Test
    void publicSearchUploadAndDeleteKeepTheirExistingUnauthenticatedContract() throws Exception {
        var file = new MockMultipartFile("file", "guide.md", "text/markdown", new byte[]{'#'});
        when(knowledge.searchFromPublicKb("配置")).thenReturn(List.of());
        when(knowledge.publicIndexMarkdown(file)).thenReturn(new KnowledgeIndexResult(null, "guide.md", 1));
        when(knowledge.publicDeleteDocument("guide.md")).thenReturn("guide.md");

        mvc.perform(get("/api/knowledge/search/public").param("query", "配置"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray());
        mvc.perform(multipart("/api/knowledge/public/documents").file(file))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.source").value("guide.md"));
        mvc.perform(delete("/api/knowledge/public/delete").param("filename", "guide.md"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("guide.md"));
    }

    private static MockHttpSession sessionFor(String userId) {
        var session = new MockHttpSession();
        session.setAttribute(SESSION_USER_ID, userId);
        return session;
    }
}
