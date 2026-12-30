package com.inshot.hx.myhelper.file.api.dto.generation;

import org.springframework.ai.tool.annotation.ToolParam;

import java.util.List;

public record ImageGenerateParams(
        @ToolParam(description = """
                给生图模型的完整提示词，包含用户要求和必要的附件说明。
                文生图可合理补充画面细节，编辑时保留用户未要求修改的内容、构图和主体特征。
                """)
        String prompt,

        @ToolParam(required = false, description = "图片宽高比，例如 1:1、16:9、9:16，默认 1:1")
        String aspectRatio,

        @ToolParam(required = false, description = "分辨率可选 1K、2K 或 4K，省略时使用模型默认值")
        String imageSize,

        @ToolParam(required = false, description = """
                参考图在本轮全部附件中的编号，从 1 开始，按使用顺序填写且不可重复。
                例如附件依次为 PDF、PNG、DOCX、JPEG 时，两张图的编号为 [2,4]。纯文生图填 [] 或省略。
                """)
        List<Integer> referenceImageIndexes
) implements FileData {
    public ImageGenerateParams {
        referenceImageIndexes = referenceImageIndexes == null ? List.of() : List.copyOf(referenceImageIndexes);
    }

    public ImageGenerateParams(String prompt, String aspectRatio, List<Integer> referenceImageIndexes) {
        this(prompt, aspectRatio, null, referenceImageIndexes);
    }

    public ImageGenerateParams(String prompt, String aspectRatio) {
        this(prompt, aspectRatio, List.of());
    }
}
