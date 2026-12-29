package com.inshot.hx.myhelper.file.persistence;

import lombok.Getter;

@Getter
public enum FileType {

    // 图片
    PNG("image/png"),
    JPEG("image/jpeg"),
    WEBP("image/webp"),

    // 文本
    TXT("text/plain"),
    MD("text/markdown"),
    CSV("text/csv"),
    HTML("text/html"),
    JSON("application/json"),
    XML("application/xml"),

    // 文档
    PDF("application/pdf"),
    DOC("application/msword"),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),

    // 表格
    XLS("application/vnd.ms-excel"),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),

    // 演示文稿
    PPT("application/vnd.ms-powerpoint"),
    PPTX("application/vnd.openxmlformats-officedocument.presentationml.presentation");

    private final String mimeType;

    FileType(String mimeType) {
        this.mimeType = mimeType;
    }
}