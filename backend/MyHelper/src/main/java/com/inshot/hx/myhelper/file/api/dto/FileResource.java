package com.inshot.hx.myhelper.file.api.dto;

import com.inshot.hx.myhelper.file.persistence.FileType;
import org.springframework.core.io.Resource;

import java.util.UUID;

public record FileResource(
        UUID fileId,
        String originalName,
        FileType fileType,
        String mimeType,
        long fileSize,
        Resource resource
) {
}