package com.inshot.hx.myhelper.chat.api.dto;

import java.util.List;

public record ChatResult(AiResponse response, List<KnowledgeReference> references) {
}
