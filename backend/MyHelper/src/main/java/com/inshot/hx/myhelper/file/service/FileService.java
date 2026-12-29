package com.inshot.hx.myhelper.file.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.DownloadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.persistence.*;
import com.inshot.hx.myhelper.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class FileService {

    private final UserRepository userRepository;
    private final StoredFileRepository storedFileRepository;
    private final FileStorageService fileStorageService;

    private static final Set<String> SUPPORTED_MIME_TYPES = SupportedType.getSupportedUploadedMimeTypes();
    private static final Set<FileType> SUPPORTED_FILE_TYPES = SupportedType.getSupportedOutputFileTypes();

    /** 挂起可能存在的消息事务，落盘后由 Repository 独立提交，后续发送失败仍保留文件。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public UploadFileResponse upload(String userId, MultipartFile file) {
        if (!StringUtils.hasText(userId)) throw new BusinessException(ResultCode.UNAUTHORIZED);
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "上传文件不能为空");
        }
        String name = file.getOriginalFilename();
        if (name == null) throw new BusinessException(ResultCode.BAD_REQUEST, "缺少文件名");
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1).strip();
        if (name.isBlank() || name.length() > 255 || name.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文件名不合法");
        }
        FileType type = resolveType(name, file.getContentType());
        var user = userRepository.findById(userId).orElseThrow(() -> new BusinessException(ResultCode.UNAUTHORIZED));
        var stored = new StoredFile(user, name, fileStorageService.uploadKey(type), type, type.getMimeType(),
                file.getSize(), FileSource.UPLOAD);
        fileStorageService.save(file, stored);
        stored.markReady();
        try {
            storedFileRepository.saveAndFlush(stored);
        } catch (RuntimeException failure) {
            fileStorageService.discard(stored, failure);
            throw failure;
        }
        return new UploadFileResponse(stored.getFileId(), name, type, stored.getMimeType(),
                stored.getFileSize(), stored.getStatus());
    }

    public DownloadFileResponse downloadFile(
            String userId,
            UUID fileId
    ) {
        if (!StringUtils.hasText(userId)) {
            throw new BusinessException(ResultCode.UNAUTHORIZED);
        }

        if (fileId == null) {
            throw new BusinessException(
                    ResultCode.BAD_REQUEST,
                    "文件ID不能为空"
            );
        }

        StoredFile storedFile = storedFileRepository
                .findByFileIdAndUser_IdAndStatus(
                        fileId,
                        userId,
                        FileStatus.READY
                )
                .orElseThrow(() -> new BusinessException(
                        ResultCode.NOT_FOUND,
                        "文件不存在或已被删除"
                ));

        FileSystemResource resource =
                fileStorageService.getFile(
                        storedFile.getStorageKey()
                );

        return new DownloadFileResponse(
                storedFile.getOriginalName(),
                storedFile.getMimeType(),
                storedFile.getFileSize(),
                resource
        );
    }

    private static FileType resolveType(String name, String contentType) {
        int dot = name.lastIndexOf('.');
        if (dot < 1) throw new BusinessException(ResultCode.BAD_REQUEST, "缺少文件扩展名");
        String extension = name.substring(dot + 1).toUpperCase(Locale.ROOT);
        FileType type;
        try {
            type = switch (extension) {
                case "JPG" -> FileType.JPEG;
                case "MARKDOWN" -> FileType.MD;
                case "HTM" -> FileType.HTML;
                default -> FileType.valueOf(extension);
            };
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "不支持的文件类型");
        }
        String mime = contentType == null ? "" : contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        boolean generic = mime.isEmpty() || mime.equals("application/octet-stream");
        boolean alias = switch (type) {
            case XML -> mime.equals("text/xml");
            case MD, CSV, JSON -> mime.equals("text/plain");
            default -> false;
        };
        if (!SupportedType.getSupportedUploadedMimeTypes().contains(type.getMimeType())
                || !(generic || alias || type.getMimeType().equals(mime))) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文件类型与扩展名不匹配");
        }
        return type;
    }


}
