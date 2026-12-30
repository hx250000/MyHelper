package com.inshot.hx.myhelper.file.api.dto.generation;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.List;

public record DocumentData(

        @ToolParam(description = "文档主标题")
        String title,

        @ToolParam(description = "按照文档内容顺序排列的内容块,至少包含一个有效内容块。")
        List<DocumentBlock> blocks

) implements FileData {
}