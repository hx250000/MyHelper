package com.inshot.hx.myhelper.file.persistence;

import com.inshot.hx.myhelper.chat.persistence.Message;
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
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.LocalDateTime;
import java.util.Objects;

/** 一条消息的一份附件。顺序从 1 开始，同一用户可跨会话复用文件。 */
@Getter
@Entity
@Table(name = "message_file", uniqueConstraints = {
        @UniqueConstraint(name = "uk_message_file_pair", columnNames = {"message_id", "file_id"}),
        @UniqueConstraint(name = "uk_message_file_order", columnNames = {"message_id", "sort_order"})
}, check = @CheckConstraint(name = "ck_message_file_order", constraint = "sort_order >= 1"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MessageFile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "message_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_message_file_message"))
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Message message;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "file_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_message_file_file"))
    private StoredFile file;

    @Enumerated(EnumType.STRING)
    @Column(name = "relation_type", length = 20, nullable = false, updatable = false)
    private FileRelationType relationType;

    @Column(name = "sort_order", nullable = false, updatable = false)
    private int sortOrder;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    public MessageFile(Message message, StoredFile file, int sortOrder) {
        this.message = Objects.requireNonNull(message, "关联消息不能为空");
        this.file = Objects.requireNonNull(file, "关联文件不能为空");
        if (!message.getConversation().getUser().getId().equals(file.getUser().getId())) {
            throw new IllegalArgumentException("文件与消息必须属于同一用户");
        }
        if (file.getStatus() != FileStatus.READY) {
            throw new IllegalArgumentException("只能关联已就绪的文件");
        }
        if (sortOrder < 1) {
            throw new IllegalArgumentException("附件序号必须从 1 开始");
        }
        this.sortOrder = sortOrder;
        this.relationType = switch (message.getRole()) {
            case USER -> FileRelationType.INPUT;
            case ASSISTANT -> {
                if (file.getSource() != FileSource.GENERATED) {
                    throw new IllegalArgumentException("助手输出只能关联生成的文件");
                }
                yield FileRelationType.OUTPUT;
            }
            default -> throw new IllegalArgumentException("仅用户和助手消息支持附件");
        };
    }

    @PrePersist
    protected void initializeTimestamp() {
        createdAt = LocalDateTime.now();
    }
}
