package com.inshot.hx.myhelper.chat.api.dto;

public record DeleteConversationResponse(
        long conversationId,
        String userId,
        String title,
        String modelName
) {
}
