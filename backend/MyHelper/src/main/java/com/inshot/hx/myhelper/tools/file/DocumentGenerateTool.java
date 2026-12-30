package com.inshot.hx.myhelper.tools.file;

import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.generation.DocumentData;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.service.FileGenerationService;
import com.inshot.hx.myhelper.tools.ChatToolContext;
import com.inshot.hx.myhelper.tools.FileGenerationTool;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

@Component
@RequiredArgsConstructor
public class DocumentGenerateTool implements FileGenerationTool {

    private final FileGenerationService fileGenerationService;

    @Tool(
            name = "generateDocument",
            description = """
            生成 Word（DOCX）或 PDF 文档。
            仅当用户明确要求生成、保存或导出文档时调用。

            支持多级标题、段落、有序列表、无序列表、
            表格及分页符。

            根据用户需求组织完整的文档内容。
            Word 使用 DOCX，PDF 使用 PDF。
            每次调用生成一个文档。
            用户要求多个文档时可以多次调用。

            生成成功后文件会作为消息附件返回，
            不要自行编造下载链接。
            """
    )
    public String generateDocument(

            @ToolParam(description = "文档类型，仅支持 DOCX 或 PDF")
            String fileType,

            @ToolParam(description = "文件展示名称，包含对应扩展名")
            String fileName,

            @ToolParam(description = "完整的结构化文档内容")
            DocumentData data,

            ToolContext toolContext
    ) {
        ChatToolContext context =
                ChatToolContext.from(toolContext);

        FileType type = parseDocumentType(fileType);

        try {
            UploadFileResponse saved =
                    fileGenerationService.generate(
                            context.userId(),
                            fileName,
                            type,
                            data,
                            List.of()
                    );

            context.addGeneratedFile(saved.fileId());

            return "文档已生成：" + saved.originalName();

        } catch (BusinessException e) {
            return "文档生成失败：" + e.getMessage();
        }
    }

    private static FileType parseDocumentType(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("文档类型不能为空");
        }

        return switch (value.strip().toUpperCase(Locale.ROOT)) {
            case "DOCX", "WORD" -> FileType.DOCX;
            case "PDF" -> FileType.PDF;
            default -> throw new IllegalArgumentException(
                    "不支持的文档类型：" + value
            );
        };
    }
}