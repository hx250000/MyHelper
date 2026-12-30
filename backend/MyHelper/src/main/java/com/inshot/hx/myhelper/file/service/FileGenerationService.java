package com.inshot.hx.myhelper.file.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.FileResource;
import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.generation.*;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.service.generation.DocumentGenerateService;
import com.inshot.hx.myhelper.file.service.generation.ImageGenerateService;
import com.inshot.hx.myhelper.file.service.generation.TextGenerateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 统一调度各文件类型的生成器，并把结果交给文件存储服务入库。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FileGenerationService {
    private static final Set<FileType> TEXT_TYPES =
            Set.of(FileType.TXT, FileType.MD, FileType.JSON, FileType.HTML, FileType.XML);
    private static final Set<FileType> DOCUMENT_TYPES =
            Set.of(FileType.DOCX, FileType.PDF);
    private static final Set<FileType> REFERENCE_IMAGE_TYPES =
            Set.of(FileType.PNG, FileType.JPEG, FileType.WEBP);

    private final TextGenerateService textGenerateService;
    private final ImageGenerateService imageGenerateService;
    private final DocumentGenerateService documentGenerateService;
    private final FileService fileService;

    private final String pathPrefix = "myhelper-generated-";

    /**
     * attachments 是服务端已校验归属、按本轮发送顺序排列的全部附件。
     */
    public UploadFileResponse generate(String userId, String fileName, FileType fileType,
                                       FileData fileData, List<FileResource> attachments) {
        YearMonth yearMonth = YearMonth.now();

        if (!StringUtils.hasText(userId)) {
            throw new BusinessException(ResultCode.UNAUTHORIZED);
        }
        if (!StringUtils.hasText(fileName)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "生成文件名不能为空");
        }
        validateFileData(fileType, fileData);

        Path temporary = null;
        try {
            temporary = Files.createTempFile(pathPrefix, "." + fileType.name().toLowerCase(Locale.ROOT));
            long fileStart = System.nanoTime();
            log.info("文件生成开始 file={} fileType={} yearMonth={} time={}",
                    fileName, fileType, yearMonth, fileStart);
            switch (fileData) {
                case TextData text -> {
                    textGenerateService.generate(fileType, text, temporary);
                }
                case ImageGenerateParams image -> {
                    var references = resolveReferenceImages(image.referenceImageIndexes(), attachments);
                    imageGenerateService.generate(image, references, temporary);
                }
                case DocumentData documentData -> {
                    documentGenerateService.generate(fileType, documentData, temporary);
                }
            }
            log.info("文件生成完成 file={} fileType={} durationMs={}",
                    fileName, fileType, elapsedMillis(fileStart));
            return fileService.saveGeneratedFile(userId, fileName, fileType, temporary);
        } catch (IOException e) {
            log.error("生成文件失败 fileType={}", fileType, e);
            throw new BusinessException(ResultCode.INTERNAL_SERVER_ERROR, "生成文件失败");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(
                    ResultCode.INTERNAL_SERVER_ERROR,
                    "文件生成被中断"
            );
        } finally {
            // 保存成功时文件通常已被移走，生成或保存失败时清理残留文件。
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException e) {
                    log.warn("生成临时文件清理失败 file={}", temporary.getFileName(), e);
                }
            }
        }
    }

    private static void validateFileData(FileType fileType, FileData data) {
        if (fileType == null || data == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文件类型和生成参数不能为空");
        }
        boolean matches = switch (data) {
            case TextData text -> TEXT_TYPES.contains(fileType);
            case ImageGenerateParams image -> fileType == FileType.PNG;
            case DocumentData doc -> DOCUMENT_TYPES.contains(fileType);
        };
        if (!matches) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文件类型与生成参数不匹配");
        }
    }

    private static List<ImageData> resolveReferenceImages(List<Integer> indexes,
                                                          List<FileResource> attachments) throws IOException {
        if (indexes.isEmpty()) {
            return List.of();
        }
        var seen = new HashSet<Integer>();
        var images = new ArrayList<ImageData>(indexes.size());
        for (Integer index : indexes) {
            if (index == null || index < 1 || attachments == null || index > attachments.size()) {
                throw new BusinessException(ResultCode.BAD_REQUEST, "参考图片编号超出附件范围");
            }
            if (!seen.add(index)) {
                throw new BusinessException(ResultCode.BAD_REQUEST, "参考图片编号不能重复");
            }
            // 编号从 1 开始，按全部附件计数，按模型指定的顺序传给生图模型。
            FileResource file = attachments.get(index - 1);
            if (file == null || file.fileType() == null || !REFERENCE_IMAGE_TYPES.contains(file.fileType())
                    || !file.fileType().getMimeType().equals(file.mimeType())
                    || file.fileSize() <= 0 || file.resource() == null) {
                throw new BusinessException(ResultCode.BAD_REQUEST, "参考附件不是有效的图片");
            }
            byte[] bytes = file.resource().getContentAsByteArray();
            if (bytes.length != file.fileSize()) {
                throw new BusinessException(ResultCode.BAD_REQUEST, "参考图片内容与文件记录不一致");
            }
            images.add(new ImageData(bytes, file.mimeType()));
        }
        return images;
    }

    private static long elapsedMillis(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }
}
