package com.inshot.hx.myhelper.file.service;

import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.entity.User;
import com.inshot.hx.myhelper.file.persistence.FileSource;
import com.inshot.hx.myhelper.file.persistence.FileStatus;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.persistence.StoredFileRepository;
import com.inshot.hx.myhelper.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:file-upload;MODE=MySQL",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.servlet.multipart.max-file-size=1KB"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({FileService.class, FileStorageService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class FileUploadTest {
    @TempDir
    static Path root;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("myhelper.files.storage-dir", () -> root.toString());
    }

    @Autowired FileService service;
    @Autowired UserRepository users;
    @Autowired StoredFileRepository files;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void uploadWithoutConversationSurvivesCallerRollback() throws IOException {
        var owner = users.saveAndFlush(new User("upload-owner", "上传人"));
        var file = new MockMultipartFile("file", "C:\\fakepath\\明细.JSON",
                "application/json; charset=utf-8", "{}".getBytes());
        var response = new TransactionTemplate(transactions).execute(tx -> {
            var upload = service.upload(owner.getId(), file);
            tx.setRollbackOnly();
            return upload;
        });

        assertNotNull(response);
        assertEquals("明细.JSON", response.originalName());
        assertEquals(FileType.JSON, response.fileType());
        assertEquals("application/json", response.mimeType());
        assertEquals(FileStatus.READY, response.status());
        var stored = files.findAll().stream().filter(f -> f.getFileId().equals(response.fileId()))
                .findFirst().orElseThrow();
        assertEquals(owner.getId(), stored.getUser().getId());
        assertEquals(FileSource.UPLOAD, stored.getSource());
        assertEquals(FileStatus.READY, stored.getStatus());
        assertEquals(2, stored.getFileSize());
        assertTrue(stored.getStorageKey().startsWith("upload/"));
        assertFalse(stored.getStorageKey().contains("明细"));
        assertArrayEquals(file.getBytes(), Files.readAllBytes(root.resolve(stored.getStorageKey())));
        assertNotEquals(response.fileId(), service.upload(owner.getId(), file).fileId());
    }

    @Test
    void invalidUploadsLeaveNoMetadataOrTemporaryFiles() throws IOException {
        var owner = users.saveAndFlush(new User("upload-invalid", "校验"));
        long before = files.count();
        for (var file : new MockMultipartFile[]{
                new MockMultipartFile("file", "空.txt", "text/plain", new byte[0]),
                new MockMultipartFile("file", "太大.txt", "text/plain", new byte[1025]),
                new MockMultipartFile("file", "伪装.pdf", "application/pdf", "hello".getBytes()),
                new MockMultipartFile("file", "错.png", "text/plain", "hello".getBytes()),
                new MockMultipartFile("file", "错.xlsx", "application/octet-stream", "hello".getBytes())
        }) {
            assertThrows(BusinessException.class, () -> service.upload(owner.getId(), file));
        }
        assertEquals(before, files.count());
        try (var paths = Files.walk(root)) {
            assertFalse(paths.anyMatch(p -> p.toString().endsWith(".part")));
        }
    }

    @Test
    void generatedFileIsMovedToOutputAndPersistedAsGenerated() throws IOException {
        var owner = users.saveAndFlush(new User("generated-owner", "生成者"));
        Path source = root.resolve("generated-source.md");
        Files.writeString(source, "# title\n\nbody");

        var response = service.saveGeneratedFile(owner.getId(), "travel-plan.md", FileType.MD, source);
        var stored = files.findAll().stream()
                .filter(file -> file.getFileId().equals(response.fileId()))
                .findFirst().orElseThrow();

        assertEquals(FileSource.GENERATED, stored.getSource());
        assertEquals(FileStatus.READY, stored.getStatus());
        assertTrue(stored.getStorageKey().startsWith("output/"));
        assertFalse(Files.exists(source));
        assertEquals("# title\n\nbody", Files.readString(root.resolve(stored.getStorageKey())));
    }
}
