package com.inshot.hx.myhelper.controller;

import com.inshot.hx.myhelper.common.api.ApiResponse;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.response.DebugSnapshot;
import com.inshot.hx.myhelper.dto.response.KnowledgeDocumentSummary;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexChunk;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexResult;
import com.inshot.hx.myhelper.entity.KnowledgeMetadata;
import com.inshot.hx.myhelper.service.KnowledgeDebugExportService;
import com.inshot.hx.myhelper.service.InternalKnowledgeService;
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

import static com.inshot.hx.myhelper.config.SessionAuthInterceptor.AUTHENTICATED_USER_ID;

@RestController
@RequestMapping("/api/knowledge")
@ConditionalOnProperty(prefix = "myhelper.knowledge",
        name = {"enabled", "upload-enabled"}, havingValue = "true")
public class KnowledgeController {

    private final InternalKnowledgeService internalKnowledgeService;
    private final KnowledgeDebugExportService debugExportService;
    private final boolean debugEnabled;

    public KnowledgeController(InternalKnowledgeService internalKnowledgeService,
                               KnowledgeDebugExportService debugExportService,
                               @Value("${KNOWLEDGE_DEBUG_ENABLED:false}") boolean debugEnabled) {
        this.internalKnowledgeService = internalKnowledgeService;
//        this.persistentKnowledgeService = persistentKnowledgeService;
        this.debugExportService = debugExportService;
        this.debugEnabled = debugEnabled;
    }

    //公共上传文件接口
    @PostMapping(value = "/public/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<KnowledgeIndexResult> uploadPublicMarkdown(
            @RequestParam("file") MultipartFile file) {
        return ApiResponse.success(internalKnowledgeService.publicIndexMarkdown(file));
    }

    //个人上传文件接口
    @PostMapping(value = "/my/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<KnowledgeIndexResult> uploadMyMarkdown(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId, @RequestParam("file") MultipartFile file) {
        return ApiResponse.success(internalKnowledgeService.userIndexMarkdown(file, userId));
    }

    @GetMapping("/public/documents")
    public ApiResponse<List<KnowledgeDocumentSummary>> listPublicDocuments() {
        return ApiResponse.success(internalKnowledgeService.listPublicDocuments());
    }

    @GetMapping("/my/documents")
    public ApiResponse<List<KnowledgeDocumentSummary>> listMyDocuments(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId) {
        return ApiResponse.success(internalKnowledgeService.listUserDocuments(userId));
    }

    @GetMapping("/my/documents/preview")
    public ResponseEntity<ApiResponse<List<KnowledgeIndexChunk>>> previewMyDocument(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId, @RequestParam("filename") String filename) {
        var chunks = internalKnowledgeService.previewUserDocument(userId, filename);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(chunks));
    }

    @GetMapping("/public/documents/preview")
    public ResponseEntity<ApiResponse<List<KnowledgeIndexChunk>>> previewPublicDocument(
            @RequestParam("filename") String filename) {
        var chunks = internalKnowledgeService.previewPublicDocument(filename);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(chunks));
    }

    //mysql
//    @PostMapping(value = "/my/mysql/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
//            produces = MediaType.APPLICATION_JSON_VALUE)
//    public ApiResponse<KnowledgeIndexResult> uploadMarkdownPersist(@RequestParam("userId") String userId,
//                                                                   @RequestParam("file") MultipartFile file) {
//        return ApiResponse.success(persistentKnowledgeService.indexMarkdown(userId, file));
//    }

    //公共查询
    @GetMapping(value = "/search/public")
    public ApiResponse<List<Document>> publicSearch(@RequestParam("query")String query){
        return ApiResponse.success(internalKnowledgeService.searchFromPublicKb(query));
    }

    //个人查询
    @GetMapping(value = "/search/my")
    public ApiResponse<List<Document>> userSearch(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId, @RequestParam("query") String query) {
        return ApiResponse.success(internalKnowledgeService.searchFromUserKb(query, userId));
    }

    @GetMapping("/search/global")
    public ResponseEntity<ApiResponse<List<Document>>> globalSearch(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId, @RequestParam("query") String query) {
        var matches = internalKnowledgeService.searchFromGlobalKb(query, userId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(matches));
    }

    //mysql
//    @GetMapping(value = "/mysql/search")
//    public ApiResponse<List<Document>> searchPersist(@RequestParam("userId")String userId, @RequestParam("query")String query){
//        return ApiResponse.success(persistentKnowledgeService.search(userId,query));
//    }
//
    //mysql
//    @GetMapping(value = "/mysql/documents/my")
//    public ApiResponse<List<String>> getMyDocuments(@RequestParam("userId")String userId){
//        return ApiResponse.success(persistentKnowledgeService.findMyDocuments(userId));
//    }

    @GetMapping("/debug")
    public ResponseEntity<ApiResponse<DebugSnapshot>> debug() throws IOException {
        if (!debugEnabled) {
            throw new BusinessException(ResultCode.NOT_FOUND, "知识库调试接口未开启");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(debugExportService.export());
    }

    @DeleteMapping("/public/delete")
    public ApiResponse<String> deleteDocuments(@RequestParam("filename") String filename){
        return ApiResponse.success(internalKnowledgeService.publicDeleteDocument(filename));
    }

    //个人delete
    @DeleteMapping("/my/delete")
    public ApiResponse<String> deleteMyDocuments(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId, @RequestParam("filename") String filename) {
        return ApiResponse.success(internalKnowledgeService.userDeleteDocument(filename, userId));
    }
}
