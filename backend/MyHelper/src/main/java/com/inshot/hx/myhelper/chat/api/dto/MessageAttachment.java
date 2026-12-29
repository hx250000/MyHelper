package com.inshot.hx.myhelper.chat.api.dto;

import com.inshot.hx.myhelper.file.persistence.FileRelationType;
import com.inshot.hx.myhelper.file.persistence.MessageFile;

import java.util.UUID;

/** 只暴露公开文件 ID 和展示信息，存储键与数据库主键留在服务端。 */
public record MessageAttachment(UUID fileId, String originalName, String mimeType, long fileSize,
                                FileRelationType relationType, int sortOrder) {

    public static MessageAttachment from(MessageFile link) {
        var file = link.getFile();
        return new MessageAttachment(file.getFileId(), file.getOriginalName(), file.getMimeType(),
                file.getFileSize(), link.getRelationType(), link.getSortOrder());
    }
}
