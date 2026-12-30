package com.inshot.hx.myhelper.file.api.dto.generation;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import org.springframework.ai.tool.annotation.ToolParam;

import javax.annotation.Nullable;
import java.util.List;

public record DocumentBlock(

        @ToolParam(description = """
            内容块类型。
            HEADING：标题，填写 level 和 text。
            PARAGRAPH：段落，填写 text。
            BULLET_LIST：无序列表，填写 items。
            NUMBERED_LIST：有序列表，填写 items。
            TABLE：表格，填写 headers 和 rows。
            PAGE_BREAK：分页符，无需其他字段。
            """)
        DocumentBlockType type,

        @ToolParam(required = false, description = "标题级别，取值为1、2、3")
        @Nullable Integer level,

        @ToolParam(required = false, description = "标题或段落正文")
        @Nullable String text,

        @ToolParam(required = false, description = "列表内容")
        @Nullable List<String> items,

        @ToolParam(required = false, description = "表格列标题")
        @Nullable List<String> headers,

        @ToolParam(required = false, description = "表格数据，每个子数组代表一行")
        @Nullable List<List<String>> rows

) {
}