package com.inshot.hx.myhelper.file.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.generation.TextData;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.service.generation.TextGenerateService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/** 统一调度各文件类型的生成器，并把结果交给文件存储服务入库。 */
@Slf4j
@Service
public class FileGenerationService {
    private static final Set<FileType> TEXT_TYPES =
            Set.of(FileType.TXT, FileType.MD, FileType.JSON, FileType.HTML, FileType.XML);

    private final TextGenerateService textGenerateService;
    private final FileService fileService;

    private final String pathPrefix = "myhelper-generated-";

    public FileGenerationService(TextGenerateService textGenerateService, FileService fileService) {
        this.textGenerateService = textGenerateService;
        this.fileService = fileService;
    }

    public UploadFileResponse generateText(String userId, String fileName, FileType fileType, String content) {
        if (!TEXT_TYPES.contains(fileType)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "当前暂不支持该文件生成类型");
        }
        if (!StringUtils.hasText(content)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文件内容不能为空");
        }

        Path temporary = null;
        try {
            temporary = Files.createTempFile(
                    pathPrefix,
                    "." + fileType.name().toLowerCase(Locale.ROOT)
            );
            textGenerateService.generate(fileType, new TextData(content), temporary);
            return fileService.saveGeneratedFile(userId, fileName, fileType, temporary);
        } catch (IOException e) {
            log.info(e.toString());
            throw new BusinessException(ResultCode.INTERNAL_SERVER_ERROR, "生成文件失败");
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // saveGeneratedFile 已经移动文件时这里通常没有文件可删。
                }
            }
        }
    }

    public UploadFileResponse generate(String userId, String fileName, FileType fileType, String content) {
        return generateText(userId, fileName, fileType, content);
    }
}
