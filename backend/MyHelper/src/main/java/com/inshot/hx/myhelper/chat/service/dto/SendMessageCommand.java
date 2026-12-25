package com.inshot.hx.myhelper.chat.service.dto;

public record SendMessageCommand(String userId, Long conversationId, String content) {
}
