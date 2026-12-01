package com.inshot.hx.myhelper.repository;

import com.inshot.hx.myhelper.entity.KnowledgeBase;
import com.inshot.hx.myhelper.entity.enums.KnowledgeVisibility;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface KnowledgeBaseRepository extends JpaRepository<KnowledgeBase, String> {

    boolean existsByUserIdAndVisibility(String userId, KnowledgeVisibility visibility);

    List<String> findFilenameByUserId(String userId);

}
