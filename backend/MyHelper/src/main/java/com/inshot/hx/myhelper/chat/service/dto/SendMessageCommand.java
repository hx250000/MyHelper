package com.inshot.hx.myhelper.chat.service.dto;

import java.util.List;
import java.util.UUID;

public record SendMessageCommand(String userId, Long conversationId, String content, List<UUID> fileIds) {

    public SendMessageCommand(String userId, Long conversationId, String content) {
        this(userId, conversationId, content, List.of());
    }
}
