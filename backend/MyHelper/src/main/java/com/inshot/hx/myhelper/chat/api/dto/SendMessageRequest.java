package com.inshot.hx.myhelper.chat.api.dto;

public record SendMessageRequest(String userId, Long conversationId, String content) {
}
