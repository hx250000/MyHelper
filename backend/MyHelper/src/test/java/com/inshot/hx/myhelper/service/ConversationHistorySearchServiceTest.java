package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.dto.response.MessageResponse;
import com.inshot.hx.myhelper.entity.enums.MessageStatus;
import com.inshot.hx.myhelper.repository.HistoryTurnEmbeddingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ConversationHistorySearchServiceTest {

    @Test
    void returnsOnlySemanticallyRelevantCompleteTurns() {
        var embeddingModel = mock(EmbeddingModel.class);
        var repository = mock(HistoryTurnEmbeddingRepository.class);
        var service = new ConversationHistorySearchService(Optional.of(embeddingModel),
                new HistoryEmbeddingCache(repository, "1", "https://embedding.test/v1"));
        var history = List.of(
                message(1L, "user", "问题一", 1L), message(2L, "assistant", "回答一", 2L),
                message(3L, "user", "问题二", 3L), message(4L, "assistant", "回答二", 4L));
        when(embeddingModel.embed(anyList())).thenReturn(List.of(
                new float[]{1, 0}, new float[]{0.95f, 0.05f}, new float[]{0, 1}));

        List<Document> results = service.search(history, "当前问题");

        assertEquals(List.of("用户：\n问题一\n助手：\n回答一"),
                results.stream().map(Document::getText).toList());
        verify(embeddingModel).embed(List.of("当前问题",
                "用户：\n问题一\n助手：\n回答一", "用户：\n问题二\n助手：\n回答二"));
        verifyNoInteractions(repository); // 无可识别模型配置时不复用持久化向量。
    }

    @Test
    void stillReturnsMatchesIfCacheReadsAndWritesFail() {
        var model = mock(OpenAiEmbeddingModel.class);
        when(model.getOptions()).thenReturn(OpenAiEmbeddingOptions.builder().model("test-model").build());
        var repository = mock(HistoryTurnEmbeddingRepository.class);
        when(repository.findAllById(List.of(2L))).thenThrow(new DataAccessResourceFailureException("unavailable"));
        when(repository.saveAllAndFlush(any())).thenThrow(new DataAccessResourceFailureException("unavailable"));
        when(model.embed(anyList())).thenReturn(List.of(new float[]{1, 0}, new float[]{1, 0}));
        var service = new ConversationHistorySearchService(Optional.of(model),
                new HistoryEmbeddingCache(repository, "1", "https://embedding.test/v1"));

        var results = service.search(List.of(message(1L, "user", "问题", 1L),
                message(2L, "assistant", "回答", 2L)), "当前问题");

        assertEquals(List.of("用户：\n问题\n助手：\n回答"), results.stream().map(Document::getText).toList());
        verify(model).embed(List.of("当前问题", "用户：\n问题\n助手：\n回答"));
        verify(repository).saveAllAndFlush(any());
    }

    private static MessageResponse message(long id, String role, String content, long sequence) {
        return new MessageResponse(id, 10L, role, content, sequence,
                MessageStatus.COMPLETED, null, null, null, null);
    }
}
