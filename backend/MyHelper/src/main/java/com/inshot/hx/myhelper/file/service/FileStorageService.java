package com.inshot.hx.myhelper.file.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.persistence.FileSource;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.persistence.StoredFile;
import com.inshot.hx.myhelper.file.persistence.SupportedType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Service;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

@Slf4j
@Service
public class FileStorageService {

    private final Path root;
    private final Path uploadDir;
    private final Path outputDir;
    private final Path tempDir;
    private final long maxBytes;

    private static final Set<String> SUPPORTED_MIME_TYPES = SupportedType.getSupportedUploadedMimeTypes();
    private static final Set<FileType> SUPPORTED_FILE_TYPES = SupportedType.getSupportedOutputFileTypes();

    public FileStorageService(@Value("${myhelper.files.storage-dir}") Path root,
                              @Value("${myhelper.files.upload-dir}") String uploadDir,
                              @Value("${myhelper.files.output-dir}") String outputDir,
                              @Value("${myhelper.files.temp-dir}") String tempDir,
                              @Value("${spring.servlet.multipart.max-file-size}") DataSize maxSize) {
        this.root = root.toAbsolutePath().normalize();
        this.uploadDir = this.root.resolve(uploadDir).normalize();
        this.outputDir = this.root.resolve(outputDir).normalize();
        this.tempDir = this.root.resolve(tempDir).normalize();
        if (!this.uploadDir.startsWith(this.root)
                || !this.outputDir.startsWith(this.root)
                || !this.tempDir.startsWith(this.root)) {
            throw new IllegalArgumentException("文件目录必须位于存储根目录内");
        }
        this.maxBytes = maxSize.toBytes();
    }

    public FileSystemResource getFile(String storageKey) {
        try {
            Path path = root.resolve(storageKey).normalize();

            if (!path.startsWith(root)
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isReadable(path)) {
                throw new BusinessException(
                        ResultCode.NOT_FOUND,
                        "文件不存在或已被删除"
                );
            }

            // 防止经过中间目录的符号链接访问存储目录之外的文件
            Path realPath = path.toRealPath();

            if (!realPath.startsWith(root.toRealPath())) {
                throw new BusinessException(
                        ResultCode.NOT_FOUND,
                        "文件不存在或已被删除"
                );
            }

            return new FileSystemResource(realPath);

        } catch (IOException e) {
            log.warn("读取文件失败", e);

            throw new BusinessException(
                    ResultCode.NOT_FOUND,
                    "文件不存在或不可读取"
            );
        }
    }

    String fileKey(FileType type, FileSource source) {
        YearMonth now = YearMonth.now();
        Path directory = switch (source){
            case UPLOAD -> uploadDir.resolve(String.valueOf(now.getYear())).resolve(String.valueOf(now.getMonthValue()));
            case GENERATED -> outputDir.resolve(String.valueOf(now.getYear())).resolve(String.valueOf(now.getMonthValue()));
        };
        Path target = directory.resolve(UUID.randomUUID() + "." + type.name().toLowerCase(Locale.ROOT));
        return root.relativize(target).toString().replace('\\', '/');
    }

    void save(MultipartFile file, StoredFile stored) {
        if (maxBytes >= 0 && file.getSize() > maxBytes) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "文件大小超过上传限制");
        }
        Path target = root.resolve(stored.getStorageKey());
        Path temp = null;
        try {
            Files.createDirectories(tempDir);
            Files.createDirectories(target.getParent());
            temp = Files.createTempFile(tempDir, "upload-", ".part");
            file.transferTo(temp);
            if (Files.size(temp) != stored.getFileSize() || !matchesFormat(temp, stored.getFileType())) {
                throw new BusinessException(ResultCode.BAD_REQUEST, "文件内容与声明的格式不符");
            }
            Files.move(temp, target);
            temp = null;
        } catch (IOException e) {
            log.error("上传文件写入失败 fileId={}", stored.getFileId(), e);
            throw new BusinessException(ResultCode.INTERNAL_SERVER_ERROR, "文件保存失败");
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException e) {
                    log.warn("上传临时文件清理失败 fileId={}", stored.getFileId(), e);
                }
            }
        }
    }

    /** 将生成器产出的文件移动到正式输出目录，并校验文件仍在存储根目录内。 */
    void saveGenerated(Path source, StoredFile stored) {
        if (source == null || stored == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "生成文件不能为空");
        }
        Path input = source.toAbsolutePath().normalize();
        Path target = root.resolve(stored.getStorageKey()).normalize();
        if (!Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS)
                || !Files.isReadable(input)
                || !target.startsWith(outputDir)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "生成文件路径不合法");
        }
        try {
            long size = Files.size(input);
            if (size <= 0 || size != stored.getFileSize() || !matchesFormat(input, stored.getFileType())) {
                throw new BusinessException(ResultCode.BAD_REQUEST, "生成文件内容无效");
            }
            Files.createDirectories(target.getParent());
            if (!input.equals(target)) {
                try {
                    Files.move(input, target);
                } catch (IOException moveFailure) {
                    Files.copy(input, target);
                    Files.delete(input);
                }
            }
        } catch (IOException e) {
            log.error("生成文件写入失败 fileId={}", stored.getFileId(), e);
            throw new BusinessException(ResultCode.INTERNAL_SERVER_ERROR, "生成文件保存失败");
        }
    }



    /** 元数据未能入库时删除已经落盘的文件。 */
    void discard(StoredFile stored, RuntimeException failure) {
        try {
            Files.deleteIfExists(root.resolve(stored.getStorageKey()));
        } catch (IOException e) {
            failure.addSuppressed(e);
            log.warn("上传文件回收失败 fileId={}", stored.getFileId(), e);
        }
    }

    /** 只检查文件头和 Office 容器的主条目，完整解析留给读取阶段。 */
    private static boolean matchesFormat(Path path, FileType type) throws IOException {
        String header;
        try (var stream = Files.newInputStream(path)) {
            header = new String(stream.readNBytes(512), StandardCharsets.ISO_8859_1);
        }
        return switch (type) {
            case PNG -> header.startsWith("\u0089PNG\r\n\u001a\n");
            case JPEG -> header.startsWith("\u00ff\u00d8\u00ff");
            case WEBP -> header.startsWith("RIFF") && header.startsWith("WEBP", 8);
            case PDF -> header.startsWith("%PDF-");
            case DOC, XLS, PPT -> header.startsWith("\u00d0\u00cf\u0011\u00e0\u00a1\u00b1\u001a\u00e1");
            case DOCX -> hasOfficePart(path, "word/document.xml");
            case XLSX -> hasOfficePart(path, "xl/workbook.xml");
            case PPTX -> hasOfficePart(path, "ppt/presentation.xml");
            case TXT, MD, CSV, HTML, JSON, XML -> !header.contains("\0");
        };
    }

    private static boolean hasOfficePart(Path path, String part) throws IOException {
        try (var zip = new ZipFile(path.toFile())) {
            return zip.getEntry("[Content_Types].xml") != null && zip.getEntry(part) != null;
        } catch (ZipException invalid) {
            return false;
        }
    }
}
