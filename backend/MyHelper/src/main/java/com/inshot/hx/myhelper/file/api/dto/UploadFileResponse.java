package com.inshot.hx.myhelper.file.api.dto;

import com.inshot.hx.myhelper.file.persistence.FileStatus;
import com.inshot.hx.myhelper.file.persistence.FileType;

import java.util.UUID;

public record UploadFileResponse(
        UUID fileId,
        String originalName,
        FileType fileType,
        String mimeType,
        long fileSize,
        FileStatus status
) {
}
