package com.inshot.hx.myhelper.controller;

import com.inshot.hx.myhelper.common.api.ApiResponse;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.response.DebugSnapshot;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexResult;
import com.inshot.hx.myhelper.service.KnowledgeDebugExportService;
import com.inshot.hx.myhelper.service.InternalKnowledgeService;
import com.inshot.hx.myhelper.service.PersistentKnowledgeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/knowledge")
@ConditionalOnProperty(prefix = "myhelper.knowledge",
        name = {"enabled", "upload-enabled"}, havingValue = "true")
public class KnowledgeController {

    private final InternalKnowledgeService internalKnowledgeService;
    private final PersistentKnowledgeService persistentKnowledgeService;
    private final KnowledgeDebugExportService debugExportService;
    private final boolean debugEnabled;

    public KnowledgeController(InternalKnowledgeService internalKnowledgeService, PersistentKnowledgeService persistentKnowledgeService, KnowledgeDebugExportService debugExportService,
                               @Value("${KNOWLEDGE_DEBUG_ENABLED:false}") boolean debugEnabled) {
        this.internalKnowledgeService = internalKnowledgeService;
        this.persistentKnowledgeService = persistentKnowledgeService;
        this.debugExportService = debugExportService;
        this.debugEnabled = debugEnabled;
    }

    @PostMapping(value = "/internal/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<KnowledgeIndexResult> uploadMarkdown(
            @RequestParam("file") MultipartFile file) {
        return ApiResponse.success(internalKnowledgeService.indexMarkdown(file));
    }
    
    @PostMapping(value = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<KnowledgeIndexResult> uploadMarkdownPersist(@RequestParam("userId") String userId,
                                                                   @RequestParam("file") MultipartFile file) {
        return ApiResponse.success(persistentKnowledgeService.indexMarkdown(userId, file));
    }

    @GetMapping(value = "/internal/search")
    public ApiResponse<List<Document>> search(@RequestParam("query")String query){
        return ApiResponse.success(internalKnowledgeService.search(query));
    }

    @GetMapping(value = "/search")
    public ApiResponse<List<Document>> searchPersist(@RequestParam("userId")String userId, @RequestParam("query")String query){
        return ApiResponse.success(persistentKnowledgeService.search(userId,query));
    }

    @GetMapping(value = "/documents/my")
    public ApiResponse<List<String>> getMyDocuments(@RequestParam("userId")String userId){
        return ApiResponse.success(persistentKnowledgeService.findMyDocuments(userId));
    }

    @GetMapping("/debug")
    public ResponseEntity<ApiResponse<DebugSnapshot>> debug() throws IOException {
        if (!debugEnabled) {
            throw new BusinessException(ResultCode.NOT_FOUND, "知识库调试接口未开启");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(debugExportService.export());
    }

    @DeleteMapping("/delete")
    public ApiResponse<String> deleteDocuments(@RequestParam("filename") String filename){
        return ApiResponse.success(internalKnowledgeService.deleteDocument(filename));
    }
}
