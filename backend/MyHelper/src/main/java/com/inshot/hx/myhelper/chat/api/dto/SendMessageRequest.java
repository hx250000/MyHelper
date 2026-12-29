package com.inshot.hx.myhelper.chat.api.dto;

import java.util.List;
import java.util.UUID;

public record SendMessageRequest(Long conversationId, String content, List<UUID> fileIds) {
}
