package com.inshot.hx.myhelper.file.api.dto.generation;

import com.fasterxml.jackson.annotation.JsonSubTypes;

@JsonSubTypes({
        @JsonSubTypes.Type(DocumentData.class),
//        @JsonSubTypes.Type(ExcelData.class),
        @JsonSubTypes.Type(ImageGenerateParams.class),
        @JsonSubTypes.Type(TextData.class)
})
public sealed interface FileData permits DocumentData, ImageGenerateParams, TextData {
}
