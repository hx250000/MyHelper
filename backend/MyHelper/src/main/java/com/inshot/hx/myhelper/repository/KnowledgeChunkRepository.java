package com.inshot.hx.myhelper.repository;

import com.inshot.hx.myhelper.entity.KnowledgeChunk;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface KnowledgeChunkRepository extends JpaRepository<KnowledgeChunk, Long> {

    @Modifying
    @Query("delete from KnowledgeChunk c where c.document.id = :documentId")
    void deleteForDocument(@Param("documentId") Long documentId);

    /** 只从选定的库读取候选；过滤在数据库内执行，不取完整文档原文。 */
    @Query("""
            select c.id as id, d.id as documentId, d.filename as filename,
                   c.sectionTitle as sectionTitle, c.content as content, c.embedding as embedding
            from KnowledgeChunk c join c.document d join d.knowledgeBase b
            where b.userId = :ownerId and d.embeddingProfile = :profile
              and (b.userId = :requesterId or b.visibility = com.inshot.hx.myhelper.entity.enums.KnowledgeVisibility.PUBLIC)
            """)
    List<ReadableChunk> findReadableChunks(@Param("requesterId") String requesterId,
                                           @Param("ownerId") String ownerId,
                                           @Param("profile") String profile);

    interface ReadableChunk {
        Long getId();
        Long getDocumentId();
        String getFilename();
        String getSectionTitle();
        String getContent();
        byte[] getEmbedding();
    }
}
