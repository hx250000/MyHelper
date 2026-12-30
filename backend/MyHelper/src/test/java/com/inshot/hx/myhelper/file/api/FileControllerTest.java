package com.inshot.hx.myhelper.file.api;

import com.inshot.hx.myhelper.file.api.dto.DownloadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.persistence.FileStatus;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.service.FileService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = FileController.class, properties = "spring.config.import=")
class FileControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean FileService fileService;

    @Test
    void bindsMultipartUserIdAndFile() throws Exception {
        var file = new MockMultipartFile("file", "test.txt", "text/plain", "hello".getBytes());
        var id = UUID.randomUUID();
        when(fileService.upload("user-a", file)).thenReturn(new UploadFileResponse(
                id, "test.txt", FileType.TXT, "text/plain", file.getSize(), FileStatus.READY));

        mvc.perform(multipart("/api/files/test/upload").file(file).param("userId", "user-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.fileId").value(id.toString()));
    }

    @Test
    void allowsTestDownloadWithoutSession() throws Exception {
        var id = UUID.randomUUID();
        var bytes = "hello".getBytes();
        when(fileService.downloadFile("user-a", id)).thenReturn(new DownloadFileResponse(
                "test.txt", "text/plain", bytes.length, new ByteArrayResource(bytes)));

        mvc.perform(get("/api/files/test/{fileId}/download", id).param("userId", "user-a"))
                .andExpect(status().isOk())
                .andExpect(content().bytes(bytes));
    }

    @Test
    void requiresSessionForRegularFileEndpoints() throws Exception {
        mvc.perform(multipart("/api/files/upload").file("file", "hello".getBytes()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/files/{fileId}/download", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(fileService);
    }

    @Test
    void rejectsMissingUserIdOrFile() throws Exception {
        mvc.perform(multipart("/api/files/test/upload").file("file", "hello".getBytes()))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/files/test/upload").param("userId", "user-a"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(fileService);
    }

    @Test
    void rejectsJsonUpload() throws Exception {
        mvc.perform(post("/api/files/test/upload").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(fileService);
    }
}
