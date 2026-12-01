package com.inshot.hx.myhelper.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.Objects;

/** 一行对应一份完整的 Markdown 原文；文档下的切片共享同一个索引指纹。 */
@Getter
@Entity
@Table(name = "knowledge_document", uniqueConstraints = {
        @UniqueConstraint(name = "uk_knowledge_document_base_filename", columnNames = {"base_user_id", "filename"})
})
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class KnowledgeDocument extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "base_user_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_knowledge_document_base"))
    private KnowledgeBase knowledgeBase;

    @Column(name = "filename", length = 255, nullable = false)
    private String filename;

    @Column(name = "markdown", columnDefinition = "MEDIUMTEXT", nullable = false)
    private String markdown;

    @Column(name = "embedding_profile", length = 64, nullable = false)
    private String embeddingProfile;

    public KnowledgeDocument(KnowledgeBase knowledgeBase, String filename, String markdown, String embeddingProfile) {
        this.knowledgeBase = Objects.requireNonNull(knowledgeBase, "所属知识库不能为空");
        this.filename = Objects.requireNonNull(filename, "文档文件名不能为空");
        replaceIndex(markdown, embeddingProfile);
    }

    /** 同名替换保留文档 ID；调用方在同一事务内替换文档切片。 */
    public void replaceIndex(String markdown, String embeddingProfile) {
        Objects.requireNonNull(embeddingProfile, "向量索引指纹不能为空");
        this.markdown = Objects.requireNonNull(markdown, "Markdown 原文不能为空");
        this.embeddingProfile = embeddingProfile;
    }
}
