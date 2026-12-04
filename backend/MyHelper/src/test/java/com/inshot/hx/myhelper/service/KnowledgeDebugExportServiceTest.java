package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.dto.response.DebugSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KnowledgeDebugExportServiceTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void exportReplacesThePreviousFileWithTheCurrentQdrantSnapshot() throws Exception {
        var output = temporaryDirectory.resolve("vectorStoreOutput.md");
        Files.writeString(output, "stale snapshot");

        var snapshot = new DebugSnapshot(
                Map.of("network.md", List.of("current-id")),
                Map.of("current-id", new DebugSnapshot.Entry(
                        "current-id", "current chunk text", Map.of("source", "network.md"))));
        var knowledgeService = mock(InternalKnowledgeService.class);
        when(knowledgeService.getAllDocuments()).thenReturn(snapshot);

        var exportService = new KnowledgeDebugExportService(
                knowledgeService, JsonMapper.builder().build(), output.toString());

        exportService.export();

        String exported = Files.readString(output);
        assertFalse(exported.contains("stale snapshot"));
        assertTrue(exported.contains("current chunk text"));
    }
}
