package com.inshot.hx.myhelper.tools.file;

import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.generation.TextData;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.service.FileGenerationService;
import com.inshot.hx.myhelper.tools.ChatToolContext;
import com.inshot.hx.myhelper.tools.FileGenerationTool;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/** 文本类文件的模型工具入口，具体格式调度交给 FileGenerationService。 */
@Component
public class TextGenerateTool implements FileGenerationTool {
    private final FileGenerationService fileGenerationService;

    public TextGenerateTool(FileGenerationService fileGenerationService) {
        this.fileGenerationService = fileGenerationService;
    }

    @Tool(name = "generateTextFile", description = """
            生成 TXT、Markdown、JSON、HTML 或 XML 文件。
            只有用户明确要求保存、导出或生成文件时才调用。
            返回文件已保存的结果，不要把文件正文放在工具返回值中。
            """)
    public String generateTextFile(
            @ToolParam(description = "文件类型，只能是 TXT、MD、JSON、HTML 或 XML")
            String fileType,
            @ToolParam(description = "文件展示名称，必须包含扩展名")
            String fileName,
            @ToolParam(description = "文件的完整正文内容")
            TextData content,
            ToolContext toolContext) {
        ChatToolContext context = ChatToolContext.from(toolContext);
        FileType type = parseTextType(fileType);
        UploadFileResponse saved = fileGenerationService.generate(
                context.userId(), fileName, type, content, List.of());
        context.addGeneratedFile(saved.fileId());
        return "文件已生成：" + saved.originalName();
    }

    private static FileType parseTextType(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("文件类型不能为空");
        }
        String normalized = value.strip().toUpperCase(Locale.ROOT);
        if (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        if ("MARKDOWN".equals(normalized)) {
            normalized = "MD";
        } else if ("HTM".equals(normalized)) {
            normalized = "HTML";
        }
        try {
            FileType type = FileType.valueOf(normalized);
            if (type == FileType.TXT || type == FileType.MD || type == FileType.JSON
                    || type == FileType.HTML || type == FileType.XML) {
                return type;
            }
        } catch (IllegalArgumentException ignored) {
            // 统一返回工具参数错误。
        }
        throw new IllegalArgumentException("不支持的文本文件类型：" + value);
    }
}
