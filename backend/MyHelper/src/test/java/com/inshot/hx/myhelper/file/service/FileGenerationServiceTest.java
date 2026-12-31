package com.inshot.hx.myhelper.file.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.FileResource;
import com.inshot.hx.myhelper.file.api.dto.UploadFileResponse;
import com.inshot.hx.myhelper.file.api.dto.generation.ImageData;
import com.inshot.hx.myhelper.file.api.dto.generation.ImageGenerateParams;
import com.inshot.hx.myhelper.file.api.dto.generation.TextData;
import com.inshot.hx.myhelper.file.persistence.FileStatus;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.service.generation.DocumentGenerateService;
import com.inshot.hx.myhelper.file.service.generation.ImageGenerateService;
import com.inshot.hx.myhelper.file.service.generation.TextGenerateService;
import com.inshot.hx.myhelper.tools.ChatToolContext;
import com.inshot.hx.myhelper.tools.file.TextGenerateTool;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.core.io.ByteArrayResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FileGenerationServiceTest {
    private final ImageGenerateService images = mock(ImageGenerateService.class);
    private final FileService files = mock(FileService.class);
    private final FileGenerationService service = new FileGenerationService(
            new TextGenerateService(), images, mock(DocumentGenerateService.class), files);

    @Test
    void textToolSavesUtf8AndRegistersTheStoredFile() {
        var chat = new ChatToolContext("user", 1, List.of());
        var saved = new UploadFileResponse(UUID.randomUUID(), "笔记.md", FileType.MD,
                "text/markdown", 8, FileStatus.READY);
        when(files.saveGeneratedFile(eq("user"), eq("笔记.md"), eq(FileType.MD), any())).thenAnswer(call -> {
            Path path = call.getArgument(3);
            assertEquals("# 笔记", Files.readString(path));
            return saved;
        });

        new TextGenerateTool(service).generateTextFile("MD", "笔记.md", new TextData("# 笔记"), new ToolContext(chat.asMap()));

        assertEquals(List.of(saved.fileId()), chat.generatedFileIds());
        verifyNoInteractions(images);
    }

    @Test
    void imageUsesOriginalAttachmentNumbersInRequestedOrderAndSavesPng() throws IOException {
        var params = new ImageGenerateParams("合成", "16:9", "2K", List.of(3, 2));
        var attachments = List.of(attachment(FileType.PDF, 1), attachment(FileType.JPEG, 2),
                attachment(FileType.WEBP, 3));
        var saved = new UploadFileResponse(UUID.randomUUID(), "合成.png", FileType.PNG,
                "image/png", 1, FileStatus.READY);
        doAnswer(call -> {
            List<ImageData> refs = call.getArgument(1);
            assertEquals(List.of("image/webp", "image/jpeg"), refs.stream().map(ImageData::mimeType).toList());
            assertArrayEquals(new byte[]{3}, refs.getFirst().bytes());
            assertArrayEquals(new byte[]{2}, refs.getLast().bytes());
            Path output = call.getArgument(2);
            assertTrue(output.toString().endsWith(".png"));
            Files.write(output, new byte[]{4});
            return null;
        }).when(images).generate(eq(params), anyList(), any());
        when(files.saveGeneratedFile(eq("user"), eq("合成.png"), eq(FileType.PNG), any())).thenAnswer(call -> {
            assertArrayEquals(new byte[]{4}, Files.readAllBytes(call.getArgument(3)));
            return saved;
        });

        assertSame(saved, service.generate("user", "合成.png", FileType.PNG, params, attachments));
    }

    @Test
    void textToImagePassesNoReferencesAndCleansUpAfterSaveFailure() throws IOException {
        var params = new ImageGenerateParams("日落", "1:1");
        var failure = new BusinessException(ResultCode.INTERNAL_SERVER_ERROR);
        when(files.saveGeneratedFile(any(), any(), any(), any())).thenThrow(failure);

        assertSame(failure, assertThrows(BusinessException.class,
                () -> service.generate("user", "日落.png", FileType.PNG, params, List.of(attachment(FileType.PNG, 1)))));
        var output = ArgumentCaptor.forClass(Path.class);
        verify(images).generate(eq(params), eq(List.of()), output.capture());
        assertFalse(Files.exists(output.getValue()));
    }

    @Test
    void rejectsInvalidReferencesBeforeCallingImageModel() {
        var attachments = List.of(attachment(FileType.PDF, 1), attachment(FileType.PNG, 2));
        for (var indexes : List.of(List.of(0), List.of(3), List.of(1), List.of(2, 2))) {
            var params = new ImageGenerateParams("合成", "1:1", indexes);
            var error = assertThrows(BusinessException.class,
                    () -> service.generate("user", "合成.png", FileType.PNG, params, attachments));
            assertEquals(ResultCode.BAD_REQUEST, error.getResultCode());
        }
        verifyNoInteractions(images, files);
    }

    @Test
    void rejectsMismatchedTypesAndInvalidJsonBeforeSaving() {
        assertThrows(BusinessException.class, () -> service.generate("user", "a.png",
                FileType.PNG, new TextData("text"), List.of()));
        assertThrows(BusinessException.class, () -> service.generate("user", "a.txt",
                FileType.TXT, new ImageGenerateParams("日落", "1:1"), List.of()));
        assertThrows(BusinessException.class, () -> service.generate("user", "a.json",
                FileType.JSON, new TextData("{"), List.of()));
        verifyNoInteractions(images, files);
    }

    @Test
    void generatorIoFailureCleansTemporaryFileAndSkipsStorage() throws IOException {
        doThrow(new IOException("write failed")).when(images).generate(any(), anyList(), any());
        var error = assertThrows(BusinessException.class, () -> service.generate("user", "a.png",
                FileType.PNG, new ImageGenerateParams("日落", "1:1"), List.of()));
        assertEquals(ResultCode.INTERNAL_SERVER_ERROR, error.getResultCode());
        var output = ArgumentCaptor.forClass(Path.class);
        verify(images).generate(any(), anyList(), output.capture());
        assertFalse(Files.exists(output.getValue()));
        verifyNoInteractions(files);
    }

    private static FileResource attachment(FileType type, int value) {
        return new FileResource(UUID.randomUUID(), "attachment", type, type.getMimeType(),
                1, new ByteArrayResource(new byte[]{(byte) value}));
    }
}
