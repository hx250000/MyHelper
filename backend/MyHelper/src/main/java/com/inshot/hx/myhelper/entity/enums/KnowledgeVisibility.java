package com.inshot.hx.myhelper.entity.enums;

import lombok.Getter;

@Getter
public enum KnowledgeVisibility {
    PRIVATE("private"),
    PUBLIC("public");

    private final String value;

    KnowledgeVisibility(String value) {
        this.value = value;
    }

    public static KnowledgeVisibility fromValue(String value) {
        return switch (value) {
            case "private" -> PRIVATE;
            case "public" -> PUBLIC;
            default -> throw new IllegalArgumentException("未知的知识库可见性：" + value);
        };
    }
}
