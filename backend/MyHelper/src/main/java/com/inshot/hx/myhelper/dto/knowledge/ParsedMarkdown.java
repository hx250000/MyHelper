package com.inshot.hx.myhelper.dto.knowledge;

import org.springframework.ai.document.Document;

import java.util.List;

public record ParsedMarkdown(String filename, String original, List<Document> chunks) {
}
