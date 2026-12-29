package com.inshot.hx.myhelper.file.persistence;

import com.inshot.hx.myhelper.chat.persistence.Conversation;
import com.inshot.hx.myhelper.chat.persistence.Message;
import com.inshot.hx.myhelper.chat.persistence.MessageRole;
import com.inshot.hx.myhelper.entity.User;
import jakarta.persistence.EntityManager;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;


import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:message-file;MODE=MySQL",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class MessageFileTest {

    @Autowired
    private EntityManager em;
    private Conversation conversation;
    private Message question;

    @BeforeEach
    void setup() {
        var user = new User("file-user", "文件测试");
        em.persist(user);
        conversation = new Conversation(user);
        em.persist(conversation);
        question = new Message(conversation, MessageRole.USER, 1, "总结附件");
        em.persist(question);
    }

    private StoredFile readyFile(String key, FileSource source) {
        var file = new StoredFile(conversation.getUser(), "资料.pdf", key, FileType.PDF, "application/pdf", 1024, source);
        file.markReady();
        em.persist(file);
        return file;
    }

    @Test
    void uploadCanBeSavedBeforeLinkingAndReadBackByPublicId() {
        var file = new StoredFile(conversation.getUser(), "资料.json", "upload/a.json", FileType.JSON,
                "application/json", 2048, FileSource.UPLOAD);
        em.persist(file);
        em.flush();
        em.clear();

        var saved = em.createQuery("select f from StoredFile f where f.fileId = :uuid", StoredFile.class)
                .setParameter("uuid", file.getFileId()).getSingleResult();
        assertEquals(FileStatus.PENDING, saved.getStatus());
        assertEquals(FileType.JSON, saved.getFileType());
        assertEquals("application/json", saved.getMimeType());
        assertEquals("JSON", em.createNativeQuery("select file_type from stored_file where id = :id")
                .setParameter("id", saved.getId()).getSingleResult());
        assertEquals("file-user", saved.getUser().getId());
        assertNotNull(saved.getCreatedAt());
        saved.markReady();
        var link = new MessageFile(em.find(Message.class, question.getId()), saved, 1);
        em.persist(link);
        em.flush();
        em.clear();

        var loaded = em.find(MessageFile.class, link.getId());
        assertEquals(question.getId(), loaded.getMessage().getId());
        assertEquals(FileRelationType.INPUT, loaded.getRelationType());
        assertEquals(1, loaded.getSortOrder());
        assertNotNull(loaded.getCreatedAt());
        assertEquals(FileStatus.READY, loaded.getFile().getStatus());
        assertEquals(file.getFileId(), loaded.getFile().getFileId());
        assertEquals("资料.json", loaded.getFile().getOriginalName());
    }

    @Test
    void generatedFileCanBeReusedInNextQuestion() {
        var file = readyFile("output/report.pdf", FileSource.GENERATED);
        var reply = new Message(conversation, MessageRole.ASSISTANT, 2, "报告已生成");
        var followUp = new Message(conversation, MessageRole.USER, 3, "修改报告");
        em.persist(reply);
        em.persist(followUp);
        var output = new MessageFile(reply, file, 1);
        var input = new MessageFile(followUp, file, 1);
        em.persist(output);
        em.persist(input);
        em.flush();
        em.clear();

        assertEquals(FileRelationType.OUTPUT, em.find(MessageFile.class, output.getId()).getRelationType());
        assertEquals(FileRelationType.INPUT, em.find(MessageFile.class, input.getId()).getRelationType());
    }

    @Test
    void allowsSameOwnerAcrossConversationsButRejectsOtherUsersAndInvalidPositions() {
        var file = readyFile("upload/a.pdf", FileSource.UPLOAD);
        var other = new Conversation(conversation.getUser());
        em.persist(other);
        var otherQuestion = new Message(other, MessageRole.USER, 1, "总结");
        assertEquals(FileRelationType.INPUT, new MessageFile(otherQuestion, file, 1).getRelationType());
        var foreign = new Conversation(new User("another-user", "其他用户"));
        var foreignQuestion = new Message(foreign, MessageRole.USER, 1, "总结");
        assertThrows(IllegalArgumentException.class, () -> new MessageFile(foreignQuestion, file, 1));
        assertThrows(IllegalArgumentException.class, () -> new MessageFile(question, file, 0));
        var reply = new Message(conversation, MessageRole.ASSISTANT, 2, "报告");
        assertThrows(IllegalArgumentException.class, () -> new MessageFile(reply, file, 1));
    }

    @Test
    void rejectsUnavailableFiles() {
        var file = new StoredFile(conversation.getUser(), "资料.pdf", "upload/a.pdf", FileType.PDF,
                "application/pdf", 2048, FileSource.UPLOAD);
        assertThrows(IllegalArgumentException.class, () -> new MessageFile(question, file, 1));
        file.markFailed();
        assertThrows(IllegalArgumentException.class, () -> new MessageFile(question, file, 1));
        file.markDeleted();
        assertThrows(IllegalStateException.class, file::markReady);
        assertThrows(IllegalArgumentException.class, () -> new MessageFile(question, file, 1));
    }

    @Test
    void preventsDuplicateFileOnSameMessage() {
        var file = readyFile("upload/a.pdf", FileSource.UPLOAD);
        em.persist(new MessageFile(question, file, 1));
        assertThrows(ConstraintViolationException.class, () -> {
            em.persist(new MessageFile(question, file, 2));
            em.flush();
        });
    }

    @Test
    void preventsDuplicatePositionOnSameMessage() {
        var first = readyFile("upload/a.pdf", FileSource.UPLOAD);
        var second = readyFile("upload/b.pdf", FileSource.UPLOAD);
        em.persist(new MessageFile(question, first, 1));
        assertThrows(ConstraintViolationException.class, () -> {
            em.persist(new MessageFile(question, second, 1));
            em.flush();
        });
    }
}
