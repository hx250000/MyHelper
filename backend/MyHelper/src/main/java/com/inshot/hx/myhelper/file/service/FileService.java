package com.inshot.hx.myhelper.file.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.DownloadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.FileResource;
import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.persistence.*;
import com.inshot.hx.myhelper.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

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
        var stored = new StoredFile(user, name, fileStorageService.fileKey(type, FileSource.UPLOAD), type, type.getMimeType(),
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

    public List<UUID> uploadAll(
            String userId,
            List<MultipartFile> files
    ) {
        if (files == null || files.isEmpty()) {
            return List.of();
        }

        List<UUID> fileIds = new ArrayList<>();

        for (MultipartFile file : files) {
            UploadFileResponse result = upload(userId, file);

            fileIds.add(result.fileId());
        }

        return fileIds;
    }

    /** 保存生成器产出的文件并登记为当前用户的 GENERATED 文件。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public UploadFileResponse saveGeneratedFile(String userId, String originalName,
                                                FileType fileType, Path generatedPath) {
        if (!StringUtils.hasText(userId)) {
            throw new BusinessException(ResultCode.UNAUTHORIZED);
        }
        String name = normalizeGeneratedName(originalName);
        if (fileType == null || !SUPPORTED_FILE_TYPES.contains(fileType)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "不支持的生成文件类型");
        }
        if (generatedPath == null || !Files.isRegularFile(generatedPath, LinkOption.NOFOLLOW_LINKS)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "生成文件不存在");
        }
        long size;
        try {
            size = Files.size(generatedPath);
        } catch (IOException e) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "无法读取生成文件");
        }
        if (size <= 0) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "生成文件不能为空");
        }

        var user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ResultCode.UNAUTHORIZED));
        var stored = new StoredFile(user, name, fileStorageService.fileKey(fileType, FileSource.GENERATED),
                fileType, fileType.getMimeType(), size, FileSource.GENERATED);
        fileStorageService.saveGenerated(generatedPath, stored);
        stored.markReady();
        try {
            storedFileRepository.saveAndFlush(stored);
        } catch (RuntimeException failure) {
            fileStorageService.discard(stored, failure);
            throw failure;
        }
        return new UploadFileResponse(stored.getFileId(), name, fileType, stored.getMimeType(),
                stored.getFileSize(), stored.getStatus());
    }

    public List<FileResource> getFileResources(
            String userId,
            List<UUID> fileIds
    ) {
        if (!StringUtils.hasText(userId)) {
            throw new BusinessException(ResultCode.UNAUTHORIZED);
        }

        if (fileIds == null || fileIds.isEmpty()) {
            return List.of();
        }

        if (fileIds.stream().anyMatch(Objects::isNull)
                || new HashSet<>(fileIds).size() != fileIds.size()) {
            throw new BusinessException(
                    ResultCode.BAD_REQUEST,
                    "文件ID不能为空或重复"
            );
        }
        List<StoredFile> files = storedFileRepository
                .findByUser_IdAndFileIdInAndStatus(
                        userId,
                        fileIds,
                        FileStatus.READY
                );
        if (files.size() != fileIds.size()) {
            throw new BusinessException(
                    ResultCode.NOT_FOUND,
                    "部分文件不存在或不可用"
            );
        }
        Map<UUID, StoredFile> fileMap = files.stream()
                .collect(Collectors.toMap(
                        StoredFile::getFileId,
                        Function.identity()
                ));
        return fileIds.stream()
                .map(fileMap::get)
                .map(file -> new FileResource(
                        file.getFileId(),
                        file.getOriginalName(),
                        file.getFileType(),
                        file.getMimeType(),
                        file.getFileSize(),
                        fileStorageService.getFile(
                                file.getStorageKey()
                        )
                ))
                .toList();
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
        log.info("file: {}, contentType: {}", name, contentType);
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
            case MD -> mime.equals("text/plain")
                    || mime.equals("text/x-markdown");
            case CSV, JSON -> mime.equals("text/plain");
            default -> false;
        };
        if (!SupportedType.getSupportedUploadedMimeTypes().contains(type.getMimeType())
                || !(generic || alias || type.getMimeType().equals(mime))) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文件类型与扩展名不匹配");
        }
        return type;
    }

    private static String normalizeGeneratedName(String originalName) {
        if (!StringUtils.hasText(originalName)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "生成文件名不能为空");
        }
        String name = originalName.substring(Math.max(originalName.lastIndexOf('/'),
                originalName.lastIndexOf('\\')) + 1).strip();
        if (name.isBlank() || name.length() > 255 || name.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "生成文件名不合法");
        }
        return name;
    }


}
