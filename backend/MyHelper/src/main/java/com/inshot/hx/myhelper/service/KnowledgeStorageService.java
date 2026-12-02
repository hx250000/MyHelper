package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.response.KnowledgeIndexResult;
import com.inshot.hx.myhelper.entity.KnowledgeBase;
import com.inshot.hx.myhelper.entity.KnowledgeChunk;
import com.inshot.hx.myhelper.entity.KnowledgeDocument;
import com.inshot.hx.myhelper.entity.User;
import com.inshot.hx.myhelper.entity.enums.KnowledgeVisibility;
import com.inshot.hx.myhelper.repository.KnowledgeBaseRepository;
import com.inshot.hx.myhelper.repository.KnowledgeChunkRepository;
import com.inshot.hx.myhelper.repository.KnowledgeDocumentRepository;
import com.inshot.hx.myhelper.repository.UserRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/** 短事务内处理数据库读写，不调用向量模型。 */
@Service
@ConditionalOnProperty(prefix = "myhelper.knowledge", name = "enabled", havingValue = "true")
@Transactional(readOnly = true)
public class KnowledgeStorageService {

    private final UserRepository users;
    private final KnowledgeBaseRepository bases;
    private final KnowledgeDocumentRepository documents;
    private final KnowledgeChunkRepository chunks;

    public KnowledgeStorageService(UserRepository users, KnowledgeBaseRepository bases,
                                   KnowledgeDocumentRepository documents, KnowledgeChunkRepository chunks) {
        this.users = users;
        this.bases = bases;
        this.documents = documents;
        this.chunks = chunks;
    }

    void requireUser(String userId) {
        users.findById(userId).filter(user -> userId.equals(user.getId()))
                .orElseThrow(KnowledgeStorageService::userNotFound);
    }

    boolean hasReadableBase(String requesterId, String ownerId) {
        return requesterId.equals(ownerId) ? bases.existsById(ownerId)
                : bases.existsByUserIdAndVisibility(ownerId, KnowledgeVisibility.PUBLIC);
    }

    List<KnowledgeChunkRepository.ReadableChunk> findReadableChunks(String requesterId, String ownerId, String profile) {
        // 预检之后可见性可能变化：实际读取切片时仍必须在 SQL 中应用同样的限制。
        return chunks.findReadableChunks(requesterId, ownerId, profile);
    }

    // 查找文档，不存在就新建，存在就整篇覆盖并替换检索索引
    @Transactional
    KnowledgeIndexResult replaceDocument(String userId, String filename, String markdown,
                                         String embeddingProfile, List<IndexedChunk> indexedChunks) {
        User user = lockUser(userId);
        KnowledgeBase base = bases.findById(userId).orElseGet(() -> bases.save(new KnowledgeBase(user)));
        KnowledgeDocument document = documents.findByKnowledgeBase_UserIdAndFilename(userId, filename)
                .orElse(null);
        if (document == null) {
            document = documents.save(new KnowledgeDocument(base, filename, markdown, embeddingProfile));
        } else {
            chunks.deleteForDocument(document.getId());
            document.replaceIndex(markdown, embeddingProfile);
        }

        var savedDocument = document;
        chunks.saveAll(indexedChunks.stream().map(chunk -> new KnowledgeChunk(savedDocument,
                chunk.number(), chunk.title(), chunk.text(), chunk.embedding())).toList());
        return new KnowledgeIndexResult(document.getId(), filename, indexedChunks.size());
    }

    @Transactional
    void updateVisibility(String userId, KnowledgeVisibility visibility) {
        lockUser(userId);
        var base = bases.findById(userId).orElseThrow(
                () -> new BusinessException(ResultCode.NOT_FOUND, "知识库不存在"));
        base.setVisibility(visibility);
    }

    public List<String> myDocuments(String userId){
        List<KnowledgeDocument> filelist=documents.findByKnowledgeBase_UserId(userId);
        List<String> filename=new ArrayList<>();
        for(KnowledgeDocument d : filelist){
            filename.add(d.getFilename());
        }
        return filename;
    }

    private User lockUser(String userId) {
        return users.findByIdForUpdate(userId).filter(user -> userId.equals(user.getId()))
                .orElseThrow(KnowledgeStorageService::userNotFound);
    }

    private static BusinessException userNotFound() {
        return new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
    }

    record IndexedChunk(int number, String title, String text, byte[] embedding) {
    }
}
