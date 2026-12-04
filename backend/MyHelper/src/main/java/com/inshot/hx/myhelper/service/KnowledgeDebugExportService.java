package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ApiResponse;
import com.inshot.hx.myhelper.dto.response.DebugSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

@Slf4j
@Service
@ConditionalOnProperty(prefix = "myhelper.knowledge",
        name = {"enabled", "upload-enabled"}, havingValue = "true")
public class KnowledgeDebugExportService {
    private final InternalKnowledgeService internalKnowledgeService;
    private final JsonMapper jsonMapper;
    private final Path outputPath;

    public KnowledgeDebugExportService(InternalKnowledgeService internalKnowledgeService, JsonMapper jsonMapper,
                                       @Value("${KNOWLEDGE_DEBUG_OUTPUT_PATH:}") String outputPath) {
        this.internalKnowledgeService = internalKnowledgeService;
        this.jsonMapper = jsonMapper;
        this.outputPath = (outputPath.isBlank() ? defaultOutputPath() : Path.of(outputPath))
                .toAbsolutePath().normalize();
    }

    /** 导出 Qdrant 当前 collection 中的全部文档正文和 metadata，不包含向量。 */
    public synchronized ApiResponse<DebugSnapshot> export() throws IOException {
        log.info("导出当前全部文档正文和 metadata");
        DebugSnapshot current = internalKnowledgeService.getAllDocuments();
        var response = ApiResponse.success(current);
        writeSnapshot(response);
        return response;
    }

    private void writeSnapshot(ApiResponse<DebugSnapshot> response) throws IOException {
        Path parent = Files.createDirectories(outputPath.getParent());
        Path temporary = Files.createTempFile(parent, ".vectorStoreOutput-", ".tmp");
        try {
            jsonMapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), response);
            Files.move(temporary, outputPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path defaultOutputPath() {
        Path backend = Path.of("backend", "MyHelper");
        Path relativeOutput = Path.of("docs", "addition", "vectorStoreOutput.md");
        return Files.isRegularFile(backend.resolve("pom.xml")) ? backend.resolve(relativeOutput) : relativeOutput;
    }
}
