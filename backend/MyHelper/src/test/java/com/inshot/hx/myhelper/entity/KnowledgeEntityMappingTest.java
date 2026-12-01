package com.inshot.hx.myhelper.entity;

import com.inshot.hx.myhelper.entity.enums.KnowledgeVisibility;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@DataJpaTest(properties = {
        "spring.autoconfigure.exclude=",
        "spring.datasource.url=jdbc:h2:mem:knowledge-mapping;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class KnowledgeEntityMappingTest {

    @Autowired
    private EntityManager entityManager;

    @Test
    void persistsMarkdownChunkAndVectorWithOwnerAndVisibility() {
        KnowledgeBase base = persistBase("alice");
        assertEquals("alice", base.getUserId());
        assertEquals(KnowledgeVisibility.PRIVATE, base.getVisibility());
        assertEquals("private", storedVisibility("alice"));

        base.setVisibility(KnowledgeVisibility.PUBLIC);
        String content = "配置说明".repeat(30000);
        String markdown = "## 配置\n" + content;
        String fingerprint = "a".repeat(64);
        KnowledgeDocument document = new KnowledgeDocument(base, "guide.md", markdown, fingerprint);
        entityManager.persist(document);
        byte[] embedding = ByteBuffer.allocate(2 * Float.BYTES).putFloat(0.25f).putFloat(-0.5f).array();
        KnowledgeChunk chunk = new KnowledgeChunk(document, 1, "配置", content, embedding);
        entityManager.persist(chunk);
        entityManager.flush();
        entityManager.clear();

        KnowledgeChunk loaded = entityManager.find(KnowledgeChunk.class, chunk.getId());
        assertEquals(1, loaded.getChunkNo());
        assertEquals("配置", loaded.getSectionTitle());
        assertEquals(content, loaded.getContent());
        assertArrayEquals(embedding, loaded.getEmbedding());
        assertEquals(markdown, loaded.getDocument().getMarkdown());
        assertEquals(fingerprint, loaded.getDocument().getEmbeddingProfile());
        assertNotNull(loaded.getDocument().getCreatedAt());
        assertEquals("alice", loaded.getDocument().getKnowledgeBase().getUser().getId());
        assertEquals(KnowledgeVisibility.PUBLIC, loaded.getDocument().getKnowledgeBase().getVisibility());
        assertEquals("public", storedVisibility("alice"));
    }

    @Test
    void defaultsToPrivateInDatabaseAndRejectsUnknownVisibility() {
        entityManager.persist(new User("alice", "alice"));
        entityManager.flush();
        insertBaseWithDatabaseDefault("alice");
        assertEquals("private", storedVisibility("alice"));

        assertThrows(PersistenceException.class, () -> entityManager.createNativeQuery(
                "update knowledge_base set visibility = 'shared' where user_id = 'alice'").executeUpdate());
    }

    @Test
    void rejectsSecondBaseForSameUser() {
        persistBase("alice");
        entityManager.flush();

        assertThrows(PersistenceException.class, () -> insertBaseWithDatabaseDefault("alice"));
    }

    @Test
    void rejectsBaseForUserWhoDoesNotExist() {
        assertThrows(PersistenceException.class, () -> insertBaseWithDatabaseDefault("missing"));
    }

    @Test
    void allowsSameFilenameAcrossBasesAndSameChunkNumberAcrossDocuments() {
        KnowledgeDocument first = persistDocument(persistBase("alice"));
        KnowledgeDocument second = persistDocument(persistBase("bob"));
        persistChunk(first);
        persistChunk(second);
        entityManager.flush();
    }

    @Test
    void rejectsDuplicateFilenameInSameBase() {
        KnowledgeBase base = persistBase("alice");
        persistDocument(base);
        entityManager.flush();

        assertThrows(PersistenceException.class, () -> {
            persistDocument(base);
            entityManager.flush();
        });
    }

    @Test
    void rejectsDuplicateChunkNumberInSameDocument() {
        KnowledgeDocument document = persistDocument(persistBase("alice"));
        persistChunk(document);
        entityManager.flush();

        assertThrows(PersistenceException.class, () -> {
            persistChunk(document);
            entityManager.flush();
        });
    }

    @Test
    void cascadesDocumentDeletionToChunksButKeepsBase() {
        KnowledgeDocument document = persistDocument(persistBase("alice"));
        KnowledgeChunk chunk = persistChunk(document);
        entityManager.flush();
        entityManager.clear();

        entityManager.remove(entityManager.find(KnowledgeDocument.class, document.getId()));
        entityManager.flush();
        entityManager.clear();

        assertNull(entityManager.find(KnowledgeChunk.class, chunk.getId()));
        assertNotNull(entityManager.find(KnowledgeBase.class, "alice"));
    }

    private KnowledgeBase persistBase(String userId) {
        User user = new User(userId, userId);
        entityManager.persist(user);
        KnowledgeBase base = new KnowledgeBase(user);
        entityManager.persist(base);
        return base;
    }

    private KnowledgeDocument persistDocument(KnowledgeBase base) {
        KnowledgeDocument document = new KnowledgeDocument(base, "guide.md", "文档", "a".repeat(64));
        entityManager.persist(document);
        return document;
    }

    private KnowledgeChunk persistChunk(KnowledgeDocument document) {
        byte[] embedding = ByteBuffer.allocate(Float.BYTES).putFloat(1.0f).array();
        KnowledgeChunk chunk = new KnowledgeChunk(document, 1, null, "文档", embedding);
        entityManager.persist(chunk);
        return chunk;
    }

    private String storedVisibility(String userId) {
        return (String) entityManager.createNativeQuery("select visibility from knowledge_base where user_id = :id", String.class)
                .setParameter("id", userId).getSingleResult();
    }

    private void insertBaseWithDatabaseDefault(String userId) {
        entityManager.createNativeQuery("""
                        insert into knowledge_base (user_id, created_at, updated_at)
                        values (:id, current_timestamp, current_timestamp)
                        """)
                .setParameter("id", userId).executeUpdate();
    }
}
