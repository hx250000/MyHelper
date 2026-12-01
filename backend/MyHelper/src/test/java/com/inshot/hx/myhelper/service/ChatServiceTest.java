package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.request.SendMessageRequest;
import com.inshot.hx.myhelper.dto.response.AiResponse;
import com.inshot.hx.myhelper.dto.response.KnowledgeReference;
import com.inshot.hx.myhelper.dto.response.MessageResponse;
import com.inshot.hx.myhelper.entity.enums.MessageStatus;
import com.inshot.hx.myhelper.tools.ChatContextBudget;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChatServiceTest {

    @Test
    void savesUserMessageWithParametersBeforeLoadingHistoryAndGeneratingReply() {
        var messageService = mock(MessageService.class);
        var aiService = mock(AiService.class);
        var service = new ChatService(messageService, aiService, Optional.empty(),
                mock(ConversationHistorySearchService.class));
        var userMessage = new MessageResponse(41L, 10L, "user", "  你好  ", 1L,
                MessageStatus.COMPLETED, null, null, null, null);
        var assistantMessage = new MessageResponse(42L, 10L, "assistant", "你好！", 2L,
                MessageStatus.COMPLETED, "test-model", 8, null, null);
        List<MessageResponse> history = List.of();
        var aiResponse = new AiResponse("你好！", null, "test-model", "stop",
                new AiResponse.TokenUsage(3, 8, 11));
        when(messageService.saveUserMessage("user-1", 10L, "  你好  ")).thenReturn(userMessage);
        when(messageService.getModelHistory("user-1", 10L, 1L, 15L)).thenReturn(history);
        when(aiService.chat(history, "  你好  ", List.of(), List.of()))
                .thenReturn(new AiService.ChatResult(aiResponse, List.of()));
        when(messageService.saveAssistantMessage("user-1", 10L, 41L, "你好！", "test-model", 8))
                .thenReturn(assistantMessage);

        var result = service.sendMessage(new SendMessageRequest("user-1", 10L, "  你好  "));

        assertSame(userMessage, result.userMessage());
        assertSame(assistantMessage, result.assistantMessage());
        assertEquals(List.of(), result.references());
        var order = inOrder(messageService, aiService);
        order.verify(aiService).validateQuestion("  你好  ");
        order.verify(messageService).saveUserMessage("user-1", 10L, "  你好  ");
        order.verify(messageService).getModelHistory("user-1", 10L, 1L, 15L);
        order.verify(aiService).chat(history, "  你好  ", List.of(), List.of());
        order.verify(messageService).saveAssistantMessage("user-1", 10L, 41L, "你好！", "test-model", 8);
        order.verifyNoMoreInteractions();
    }

    @Test
    void retrievesKnowledgeWhenAvailableAndPassesItToChat() {
        var messages = mock(MessageService.class);
        var aiService = mock(AiService.class);
        var knowledge = mock(InternalKnowledgeService.class);
        var service = new ChatService(messages, aiService, Optional.of(knowledge),
                mock(ConversationHistorySearchService.class));
        var question = "演练是哪天？";
        var userMessage = new MessageResponse(41L, 10L, "user", question, 1L,
                MessageStatus.COMPLETED, null, null, null, null);
        List<MessageResponse> history = List.of();
        var documents = List.of(new Document("演练日是每月 17 日。", Map.of("source", "drill.md")));
        var references = List.of(new KnowledgeReference("drill.md", null));
        when(messages.saveUserMessage("user-1", 10L, question)).thenReturn(userMessage);
        when(messages.getModelHistory("user-1", 10L, 1L, 15L)).thenReturn(history);
        when(knowledge.search(question)).thenReturn(documents);
        when(aiService.chat(history, question, documents, List.of()))
                .thenReturn(new AiService.ChatResult(new AiResponse("17 日", null, "test-model", "stop", null), references));
        var reply = new MessageResponse(42L, 10L, "assistant", "17 日", 2L,
                MessageStatus.COMPLETED, "test-model", 0, null, null);
        when(messages.saveAssistantMessage("user-1", 10L, 41L, "17 日", "test-model", 0))
                .thenReturn(reply);

        var result = service.sendMessage(new SendMessageRequest("user-1", 10L, question));
        assertSame(reply, result.assistantMessage());
        assertEquals(references, result.references());

        var order = inOrder(knowledge, aiService);
        order.verify(knowledge).search(question);
        order.verify(aiService).chat(history, question, documents, List.of());
    }

    @Test
    void rejectsQuestionOverBudgetBeforeAnyPersistenceOrModelCall() {
        var messages = mock(MessageService.class);
        var model = mock(ChatModel.class);
        var service = new ChatService(messages, new AiService(model, new ChatContextBudget(5)), Optional.empty(),
                mock(ConversationHistorySearchService.class));

        var error = assertThrows(BusinessException.class,
                () -> service.sendMessage(new SendMessageRequest("user-1", 10L, "too many tokens")));

        assertEquals(ResultCode.BAD_REQUEST, error.getResultCode());
        verifyNoInteractions(messages, model);
    }

    @Test
    void searchesOlderTurnsAndKeepsTheLatestTurnAsDialogueContext() {
        var messages = mock(MessageService.class);
        var aiService = mock(AiService.class);
        var historySearch = mock(ConversationHistorySearchService.class);
        var service = new ChatService(messages, aiService, Optional.empty(), historySearch);
        var question = "现在该怎么做？";
        var currentQuestion = message(51L, "user", "旧问题", 1L);
        var currentAnswer = message(52L, "assistant", "旧回答", 2L);
        var recentQuestion = message(53L, "user", "最近的问题", 3L);
        var recentAnswer = message(54L, "assistant", "最近的回答", 4L);
        var currentMessage = message(61L, "user", question, 5L);
        var answer = message(62L, "assistant", "完成", 6L);
        var candidateHistory = List.of(currentQuestion, currentAnswer, recentQuestion, recentAnswer);
        var recentHistory = List.of(recentQuestion, recentAnswer);
        var memory = List.of(new Document("用户：旧问题\n助手：旧回答"));
        var response = new AiService.ChatResult(new AiResponse("完成", null, "test-model", "stop", null),
                List.of());

        when(historySearch.isAvailable()).thenReturn(true);
        when(messages.saveUserMessage("user-1", 10L, question)).thenReturn(currentMessage);
        when(messages.getModelHistory("user-1", 10L, 5L, 100L)).thenReturn(candidateHistory);
        when(historySearch.search(List.of(currentQuestion, currentAnswer), question)).thenReturn(memory);
        when(aiService.chat(recentHistory, question, List.of(), memory)).thenReturn(response);
        when(messages.saveAssistantMessage("user-1", 10L, 61L, "完成", "test-model", 0)).thenReturn(answer);

        service.sendMessage(new SendMessageRequest("user-1", 10L, question));

        org.mockito.Mockito.verify(historySearch).search(List.of(currentQuestion, currentAnswer), question);
        org.mockito.Mockito.verify(aiService).chat(recentHistory, question, List.of(), memory);
    }

    private static MessageResponse message(long id, String role, String content, long sequence) {
        return new MessageResponse(id, 10L, role, content, sequence,
                MessageStatus.COMPLETED, null, null, null, null);
    }
}
