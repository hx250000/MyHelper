package com.inshot.hx.myhelper.file.api;

import com.inshot.hx.myhelper.common.api.ApiResponse;
import com.inshot.hx.myhelper.file.api.dto.DownloadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.service.FileService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static com.inshot.hx.myhelper.config.SessionAuthInterceptor.AUTHENTICATED_USER_ID;

@RestController
@RequestMapping("/api/files")
public class FileController {
    @Autowired
    private FileService fileService;

    @PostMapping(value = "/test/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<UploadFileResponse> testUpload(
            @RequestParam("userId") String userId,
            @RequestParam("file") MultipartFile file) {
        return ApiResponse.success(fileService.upload(userId, file));
    }

    @PostMapping(
            value = "/upload",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE
    )
    public ApiResponse<UploadFileResponse> uploadFile(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId,
            @RequestParam("file") MultipartFile file
    ) {
        return ApiResponse.success(
                fileService.upload(userId, file)
        );
    }

    @GetMapping("/test/{fileId}/download")
    public ResponseEntity<Resource> testDownload(
            @PathVariable UUID fileId,
            @RequestParam("userId") String userId
    ){
        DownloadFileResponse result =
                fileService.downloadFile(userId, fileId);

        ContentDisposition disposition =
                ContentDisposition.attachment()
                        .filename(
                                result.originalName(),
                                StandardCharsets.UTF_8
                        )
                        .build();

        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        disposition.toString()
                )
                .header("X-Content-Type-Options", "nosniff")
                .contentType(
                        MediaType.parseMediaType(result.mimeType())
                )
                .contentLength(result.fileSize())
                .body(result.resource());
    }

    @GetMapping("/{fileId}/download")
    public ResponseEntity<Resource> download(
            @PathVariable UUID fileId,
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId
    ) {
        DownloadFileResponse result =
                fileService.downloadFile(userId, fileId);

        ContentDisposition disposition =
                ContentDisposition.attachment()
                        .filename(
                                result.originalName(),
                                StandardCharsets.UTF_8
                        )
                        .build();

        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        disposition.toString()
                )
                .header("X-Content-Type-Options", "nosniff")
                .contentType(
                        MediaType.parseMediaType(result.mimeType())
                )
                .contentLength(result.fileSize())
                .body(result.resource());
    }

}
