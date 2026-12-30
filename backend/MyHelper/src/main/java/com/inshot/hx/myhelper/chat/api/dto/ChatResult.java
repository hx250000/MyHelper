package com.inshot.hx.myhelper.chat.api.dto;

import java.util.List;
import java.util.UUID;

/** 模型最终回复、知识库引用和本轮工具实际生成的文件。 */
public record ChatResult(
        AiResponse response,
        List<KnowledgeReference> references,
        List<UUID> generatedFileIds
) {
    public ChatResult {
        references = List.copyOf(references);
        generatedFileIds = List.copyOf(generatedFileIds);
    }

    public ChatResult(AiResponse response, List<KnowledgeReference> references) {
        this(response, references, List.of());
    }
}
