package com.inshot.hx.myhelper.controller;

import com.inshot.hx.myhelper.dto.response.KnowledgeDocumentSummary;
import com.inshot.hx.myhelper.service.InternalKnowledgeService;
import com.inshot.hx.myhelper.service.KnowledgeDebugExportService;
import com.inshot.hx.myhelper.service.PersistentKnowledgeService;
import org.junit.jupiter.api.Test;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class KnowledgeControllerTest {

    @Test
    void listsPublicAndPersonalDocumentSummaries() throws Exception {
        var knowledge = mock(InternalKnowledgeService.class);
        when(knowledge.listPublicDocuments()).thenReturn(
                List.of(new KnowledgeDocumentSummary("guide.md", 2, "public")));
        when(knowledge.listUserDocuments("user-a")).thenReturn(
                List.of(new KnowledgeDocumentSummary("notes.md", 3, "user-a")));
        var mvc = MockMvcBuilders.standaloneSetup(new KnowledgeController(knowledge,
                mock(PersistentKnowledgeService.class), mock(KnowledgeDebugExportService.class), false)).build();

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
}
