package com.inshot.hx.myhelper.entity;

import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.util.Objects;

/** 一行对应文档中的一个切片，序号从 1 开始。 */
@Getter
@Entity
@Table(name = "knowledge_chunk", uniqueConstraints = {
        @UniqueConstraint(name = "uk_knowledge_chunk_document_no", columnNames = {"document_id", "chunk_no"})
}, check = @CheckConstraint(name = "ck_knowledge_chunk_no", constraint = "chunk_no >= 1"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class KnowledgeChunk {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "document_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_knowledge_chunk_document"))
    @OnDelete(action = OnDeleteAction.CASCADE)
    private KnowledgeDocument document;

    @Column(name = "chunk_no", nullable = false, updatable = false)
    private int chunkNo;

    @Column(name = "section_title", columnDefinition = "TEXT")
    private String sectionTitle;

    @Column(name = "content", columnDefinition = "MEDIUMTEXT", nullable = false)
    private String content;

    /** 每维一个 float32，按大端字节顺序编码。 */
    @Lob
    @Column(name = "embedding", columnDefinition = "BLOB", nullable = false)
    private byte[] embedding;

    public KnowledgeChunk(KnowledgeDocument document, int chunkNo, String sectionTitle, String content, byte[] embedding) {
        this.document = Objects.requireNonNull(document, "所属文档不能为空");
        if (chunkNo < 1) {
            throw new IllegalArgumentException("切片序号必须从 1 开始");
        }
        this.chunkNo = chunkNo;
        this.sectionTitle = sectionTitle;
        this.content = Objects.requireNonNull(content, "切片正文不能为空");
        this.embedding = Objects.requireNonNull(embedding, "切片向量不能为空");
    }
}
