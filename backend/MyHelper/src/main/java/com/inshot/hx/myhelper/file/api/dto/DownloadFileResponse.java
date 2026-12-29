package com.inshot.hx.myhelper.file.api.dto;

import org.springframework.core.io.Resource;

public record DownloadFileResponse(
        String originalName,
        String mimeType,
        long fileSize,
        Resource resource
) {
}
