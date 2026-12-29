package com.inshot.hx.myhelper.chat.api.dto;

import com.inshot.hx.myhelper.chat.persistence.Message;
import com.inshot.hx.myhelper.chat.persistence.MessageStatus;

import java.time.LocalDateTime;
import java.util.List;

/** 消息的对外视图，不序列化会话、用户等 JPA 关联。 */
public record MessageResponse(Long id, Long conversationId, String role, String content,
                              Long sequence, MessageStatus status, String modelName,
                              Integer tokenCount, LocalDateTime createdAt, LocalDateTime updatedAt,
                              List<String> referenceSources, List<MessageAttachment> attachments) {

    public MessageResponse {
        referenceSources = referenceSources == null ? List.of() : List.copyOf(referenceSources);
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }

    public static MessageResponse from(Message message) {
        return from(message, List.of());
    }

    public static MessageResponse from(Message message, List<MessageAttachment> attachments) {
        return new MessageResponse(message.getId(), message.getConversation().getId(),
                message.getRole().getValue(), message.getContent(), message.getSequence(),
                message.getStatus(), message.getModelName(), message.getTokenCount(),
                message.getCreatedAt(), message.getUpdatedAt(), message.getReferenceSources(), attachments);
    }
}
