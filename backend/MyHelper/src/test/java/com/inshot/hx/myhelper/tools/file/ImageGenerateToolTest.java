package com.inshot.hx.myhelper.tools.file;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.FileResource;
import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.generation.ImageGenerateParams;
import com.inshot.hx.myhelper.file.persistence.FileStatus;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.service.FileGenerationService;
import com.inshot.hx.myhelper.tools.ChatToolContext;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ByteArrayResource;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ImageGenerateToolTest {
    private final FileGenerationService files = mock(FileGenerationService.class);
    private final ToolCallback callback = ToolCallbacks.from(new ImageGenerateTool(files))[0];
    private final UploadFileResponse saved = new UploadFileResponse(UUID.randomUUID(), "海报.png",
            FileType.PNG, "image/png", 123, FileStatus.READY);
    private static final String TEXT_TO_IMAGE = """
            {"fileName":"海报.png","params":{"prompt":"海边日落"}}
            """;

    @Test
    void schemaExposesOnlyFileNameAndImageParameters() {
        var definition = callback.getToolDefinition();
        assertThat(definition.name()).isEqualTo("generateImage");
        var schema = JsonMapper.shared().readTree(definition.inputSchema());
        assertThat(schema.path("properties").propertyNames()).containsExactlyInAnyOrder("fileName", "params");
        var params = schema.at("/properties/params");
        assertThat(params.path("properties").propertyNames())
                .containsExactlyInAnyOrder("prompt", "aspectRatio", "imageSize", "referenceImageIndexes");
        assertThat(params.path("required").toString()).isEqualTo("[\"prompt\"]");
        assertThat(params.at("/properties/referenceImageIndexes/description").asString()).contains("全部附件");
    }

    @Test
    void generatesFromPromptAloneAndRegistersOnlyTheSavedId() {
        var chat = new ChatToolContext("user", 1, List.of());
        when(files.generate("user", "海报.png", FileType.PNG, new ImageGenerateParams("海边日落", null),
                List.of())).thenReturn(saved);

        String result = callback.call(TEXT_TO_IMAGE, new ToolContext(chat.asMap()));

        assertThat(result).contains("图片已生成", saved.originalName()).doesNotContain(saved.fileId().toString());
        assertThat(chat.generatedFileIds()).containsExactly(saved.fileId());
    }

    @Test
    void editingKeepsTheOriginalAttachmentNumbersAndUsesTheAuthenticatedUser() {
        var attachments = List.of(attachment(FileType.PDF), attachment(FileType.PNG), attachment(FileType.JPEG));
        var chat = new ChatToolContext("owner", 1, attachments);
        var params = new ImageGenerateParams("替换背景", "16:9", "2K", List.of(3, 2));
        when(files.generate("owner", "海报.png", FileType.PNG, params, attachments)).thenReturn(saved);

        callback.call("""
                {"fileName":"海报.png","params":{"prompt":"替换背景","imageSize":"2K",
                    "aspectRatio":"16:9","referenceImageIndexes":[3,2]}}
                """, new ToolContext(chat.asMap()));

        verify(files).generate("owner", "海报.png", FileType.PNG, params, attachments);
        assertThat(chat.generatedFileIds()).containsExactly(saved.fileId());
    }

    @Test
    void failureDoesNotRegisterAnAttachment() {
        var chat = new ChatToolContext("user", 1, List.of());
        when(files.generate(any(), any(), any(), any(), any()))
                .thenThrow(new BusinessException(ResultCode.AI_UNAVAILABLE, "生图模型调用失败"));

        assertThat(callback.call(TEXT_TO_IMAGE, new ToolContext(chat.asMap()))).contains("图片未生成", "生图模型调用失败");
        assertThat(chat.generatedFileIds()).isEmpty();
    }

    @Test
    void rejectsMissingContextOrInvalidNameBeforeGeneration() {
        var chat = new ChatToolContext("user", 1, List.of());
        assertThrows(IllegalArgumentException.class, () -> callback.call(TEXT_TO_IMAGE));
        for (String name : List.of("../海报.png", "海报.jpg", ".png")) {
            assertThat(callback.call(TEXT_TO_IMAGE.replace("海报.png", name), new ToolContext(chat.asMap())))
                    .contains("图片未生成");
        }
        verifyNoInteractions(files);
        assertThat(chat.generatedFileIds()).isEmpty();
    }

    private static FileResource attachment(FileType type) {
        return new FileResource(UUID.randomUUID(), "原稿", type, type.getMimeType(),
                1, new ByteArrayResource(new byte[]{1}));
    }
}
