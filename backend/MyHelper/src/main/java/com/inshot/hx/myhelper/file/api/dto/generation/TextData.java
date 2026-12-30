package com.inshot.hx.myhelper.file.api.dto.generation;

import java.util.Objects;

/** 文本文件的完整正文。 */
public record TextData(String content) implements FileData {
    public TextData {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("文本内容不能为空");
        }
        content = Objects.requireNonNull(content);
    }
}
