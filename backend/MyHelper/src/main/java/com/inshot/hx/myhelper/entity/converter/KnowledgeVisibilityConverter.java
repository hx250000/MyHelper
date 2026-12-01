package com.inshot.hx.myhelper.entity.converter;

import com.inshot.hx.myhelper.entity.enums.KnowledgeVisibility;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** 数据库保存小写的 private/public。 */
@Converter
public class KnowledgeVisibilityConverter implements AttributeConverter<KnowledgeVisibility, String> {

    @Override
    public String convertToDatabaseColumn(KnowledgeVisibility visibility) {
        return visibility == null ? null : visibility.getValue();
    }

    @Override
    public KnowledgeVisibility convertToEntityAttribute(String value) {
        return value == null ? null : KnowledgeVisibility.fromValue(value);
    }
}
