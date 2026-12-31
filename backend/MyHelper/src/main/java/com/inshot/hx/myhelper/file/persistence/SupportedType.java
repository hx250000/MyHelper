package com.inshot.hx.myhelper.file.persistence;

import java.util.Set;

public class SupportedType {
    private static final Set<String> SUPPORTED_UPLOADED_MIME_TYPES = Set.of(
            // 图片
            "image/jpeg",
            "image/png",
            "image/webp",

            // 纯文本
            "text/plain",
            "text/markdown",
            "text/x-markdown",
            "text/csv",
            "text/html",

            // 结构化文本
            "application/json",
            "application/xml",
            "text/xml",

            // PDF
            "application/pdf",
            // Word
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            // Excel
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            // PowerPoint
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",

            // 音频
            "audio/mpeg",
            "audio/mp3",
            "audio/wav",
            "audio/flac",
            "audio/ogg",
            "audio/mp4",
            "audio/m4a",
            "audio/webm",

            // 视频
            "video/mp4",
            "video/quicktime",
            "video/webm",
            "video/mpeg",
            "video/3gpp"
    );
    private static final Set<FileType> SUPPORTED_OUTPUT_FILE_TYPES = Set.of(
            FileType.DOCX,
            FileType.HTML,
            FileType.JSON,
            FileType.MD,
            FileType.PDF,
            FileType.PNG,
            FileType.TXT,
            FileType.XLSX,
            FileType.XML
    );

    public static Set<String> getSupportedUploadedMimeTypes() {
        return SUPPORTED_UPLOADED_MIME_TYPES;
    }

    public static Set<FileType> getSupportedOutputFileTypes() {
        return SUPPORTED_OUTPUT_FILE_TYPES;
    }


}
