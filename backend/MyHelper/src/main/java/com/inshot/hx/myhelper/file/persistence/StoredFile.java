package com.inshot.hx.myhelper.file.persistence;

import com.inshot.hx.myhelper.entity.BaseTimeEntity;
import com.inshot.hx.myhelper.entity.User;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Objects;
import java.util.UUID;

/** 文件归用户所有，消息通过 MessageFile 引用已保存的文件。 */
@Getter
@Entity
@Table(name = "stored_file", uniqueConstraints = {
        @UniqueConstraint(name = "uk_stored_file_file_id", columnNames = "file_id"),
        @UniqueConstraint(name = "uk_stored_file_storage_key", columnNames = "storage_key")
}, indexes = {
        @Index(name = "idx_stored_file_user_created", columnList = "user_id, created_at")
}, check = @CheckConstraint(name = "ck_stored_file_size", constraint = "file_size > 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StoredFile extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 对外引用使用 UUID，消息关联表使用内部主键。 */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "file_id", length = 36, nullable = false, updatable = false)
    private UUID fileId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_stored_file_user"))
    private User user;

    @Column(name = "original_name", length = 255, nullable = false, updatable = false)
    private String originalName;

    /** 由存储服务分配的相对路径或对象键，原文件名仅用于展示。 */
    @Column(name = "storage_key", length = 512, nullable = false, updatable = false)
    private String storageKey;

    /** 文件格式按枚举名称保存，沿用 VARCHAR 列，枚举顺序不影响已有记录。 */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "file_type", length = 20, nullable = false, updatable = false)
    private FileType fileType;

    /** 文件自身的 MIME 类型。模型所需的兼容转换只在调用时进行。 */
    @Column(name = "mime_type", length = 128, nullable = false, updatable = false)
    private String mimeType;

    @Column(name = "file_size", nullable = false, updatable = false)
    private long fileSize;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", length = 20, nullable = false, updatable = false)
    private FileSource source;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20, nullable = false)
    private FileStatus status = FileStatus.PENDING;

    public StoredFile(User user, String originalName, String storageKey,
                      FileType fileType, String mimeType, long fileSize, FileSource source) {
        this.user = Objects.requireNonNull(user, "文件所属用户不能为空");
        this.fileId = UUID.randomUUID();
        this.originalName = requireText(originalName, 255, "文件名");
        this.storageKey = requireText(storageKey, 512, "存储键");
        this.fileType = Objects.requireNonNull(fileType, "文件类型不能为空");
        this.mimeType = requireText(mimeType, 128, "MIME 类型");
        if (fileSize <= 0) {
            throw new IllegalArgumentException("文件大小必须大于 0 字节");
        }
        this.fileSize = fileSize;
        this.source = Objects.requireNonNull(source, "文件来源不能为空");
    }

    private static String requireText(String value, int maxLength, String label) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException(label + "不能为空或超过 " + maxLength + " 个字符");
        }
        return value;
    }

    public void markReady() {
        finish(FileStatus.READY);
    }

    public void markFailed() {
        finish(FileStatus.FAILED);
    }

    private void finish(FileStatus result) {
        if (status != FileStatus.PENDING) {
            throw new IllegalStateException("只有待处理文件可以标记处理结果");
        }
        status = result;
    }

    public void markDeleted() {
        status = FileStatus.DELETED;
    }
}
