package com.inshot.hx.myhelper.tools.file;

import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.generation.ImageGenerateParams;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.service.FileGenerationService;
import com.inshot.hx.myhelper.tools.ChatToolContext;
import com.inshot.hx.myhelper.tools.FileGenerationTool;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** 每次调用生成一张 PNG，文件归属和可用参考图由本轮聊天上下文确定。 */
@Component
public class ImageGenerateTool implements FileGenerationTool {
    private final FileGenerationService fileGenerationService;

    public ImageGenerateTool(FileGenerationService fileGenerationService) {
        this.fileGenerationService = fileGenerationService;
    }

    @Tool(name = "generateImage", description = """
            仅当用户明确要求绘制、生成或编辑图片时调用，每次输出一张 PNG。
            仅分析图片、描述图片或编写生图提示词时不要调用。
            编辑图片时必须指定本轮附件中的原图编号，缺少原图时请用户上传。
            成功后图片会作为回复附件展示，不要编造下载链接或重复生成。
            """)
    public String generateImage(
            @ToolParam(description = "图片展示名称，包含 .png 扩展名，不含路径")
            String fileName,
            @ToolParam(description = "本次生成或编辑一张图片的完整参数")
            ImageGenerateParams params,
            ToolContext toolContext) {
        ChatToolContext context = ChatToolContext.from(toolContext);
        if (!StringUtils.hasText(fileName) || !StringUtils.endsWithIgnoreCase(fileName, ".png")
                || fileName.length() <= 4 || fileName.length() > 255 || fileName.contains("/")
                || fileName.contains("\\") || fileName.chars().anyMatch(Character::isISOControl)) {
            return "图片未生成，请使用不含路径的有效 .png 文件名。";
        }
        UploadFileResponse saved;
        try {
            saved = fileGenerationService.generate(
                    context.userId(), fileName, FileType.PNG, params, context.attachments());
        } catch (BusinessException e) {
            return "图片未生成：" + e.getMessage() + "。请告知用户，不要自动重试。";
        }
        context.addGeneratedFile(saved.fileId());
        return "图片已生成：" + saved.originalName();
    }
}
