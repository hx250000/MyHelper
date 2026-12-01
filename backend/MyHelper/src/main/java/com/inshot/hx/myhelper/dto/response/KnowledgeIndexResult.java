package com.inshot.hx.myhelper.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

public record KnowledgeIndexResult(@JsonInclude(JsonInclude.Include.NON_NULL) Long documentId,
                                   String source, int chunkCount) {
}
