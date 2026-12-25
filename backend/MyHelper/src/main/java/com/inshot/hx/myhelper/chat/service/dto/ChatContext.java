package com.inshot.hx.myhelper.chat.service.dto;

import com.inshot.hx.myhelper.chat.api.dto.MessageResponse;
import org.springframework.ai.document.Document;

import java.util.List;

public record ChatContext(List<MessageResponse> dialogueHistory, List<Document> knowledge,
                          List<Document> historyReferences) {
}
