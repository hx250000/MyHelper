package com.inshot.hx.myhelper.file.service.generation;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.generation.TextData;
import com.inshot.hx.myhelper.file.persistence.FileType;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

@Slf4j
@Service
public class TextGenerateService {

    private final Set<FileType> SUPPORTED_TYPE = Set.of(FileType.TXT, FileType.MD, FileType.JSON, FileType.HTML, FileType.XML);

    private static final ObjectReader JSON_READER = JsonMapper.shared().reader()
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public void generate(FileType fileType, TextData data, Path path)
            throws IOException {
        if (data == null || path == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文本生成参数不能为空");
        }
        if (!SUPPORTED_TYPE.contains(fileType)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文本生成服务不支持该文件类型");
        }
        if (fileType == FileType.JSON) {
            try {
                JSON_READER.readTree(data.content());
            } catch (JacksonException ex) {
                log.warn("模型返回的 JSON 格式无效 file={} errorType={}",
                        path.getFileName(), ex.getClass().getSimpleName());
                throw new BusinessException(ResultCode.BAD_REQUEST, "模型返回的 JSON 格式无效");
            }
        }

        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        Files.writeString(
                path,
                data.content(),
                StandardCharsets.UTF_8
        );
    }
}
