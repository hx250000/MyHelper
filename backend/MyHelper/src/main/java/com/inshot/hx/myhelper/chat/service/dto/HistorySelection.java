package com.inshot.hx.myhelper.chat.service.dto;

import org.springframework.ai.chat.messages.Message;

import java.util.List;

public record HistorySelection(List<Message> messages, int estimatedTokens) {
}
