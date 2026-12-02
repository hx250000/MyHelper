package com.inshot.hx.myhelper.repository;

import com.inshot.hx.myhelper.entity.KnowledgeDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface KnowledgeDocumentRepository extends JpaRepository<KnowledgeDocument, Long> {

    Optional<KnowledgeDocument> findByKnowledgeBase_UserIdAndFilename(String userId, String filename);

    List<KnowledgeDocument> findByKnowledgeBase_UserId(String userId);
}
