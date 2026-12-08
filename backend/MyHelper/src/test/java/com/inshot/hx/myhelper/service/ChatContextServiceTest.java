package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.request.SendMessageRequest;
import com.inshot.hx.myhelper.dto.response.KnowledgeReference;
import com.inshot.hx.myhelper.dto.response.MessageResponse;
import com.inshot.hx.myhelper.entity.enums.MessageStatus;
import com.inshot.hx.myhelper.tools.ChatContextBudget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatContextServiceTest {

    private static final String USER_ID = "user-a";
    private static final long CONVERSATION_ID = 42L;
    private static final String QUESTION = "DNS 怎么配置？";
    private static final String REPLY = "结合个人配置和公共指南。";
    private static final Document PUBLIC_KNOWLEDGE =
            new Document("## 通用规则\nDNS 使用 UDP。", Map.of("source", "public.md"));
    private static final Document PERSONAL_KNOWLEDGE =
            new Document("## 我的配置\n使用内网 DNS。", Map.of("source", "personal.md"));
    private static final MessageResponse USER_MESSAGE = new MessageResponse(1L, CONVERSATION_ID,
            "user", QUESTION, 1L, MessageStatus.COMPLETED, null, null, null, null);

    private final MessageService messages = mock(MessageService.class);
    private final ConversationHistorySearchService history = mock(ConversationHistorySearchService.class);
    private final ChatModel model = mock(ChatModel.class);
    private final InternalKnowledgeService knowledge = mock(InternalKnowledgeService.class);

    @Test
    void chatSendsPublicAndCurrentUsersPersonalKnowledgeToModel() {
        when(knowledge.searchFromPublicKb(QUESTION)).thenReturn(List.of(PUBLIC_KNOWLEDGE));
        when(knowledge.searchFromUserKb(QUESTION, USER_ID)).thenReturn(List.of(PERSONAL_KNOWLEDGE));
        when(messages.getModelHistory(USER_ID, CONVERSATION_ID, 1L, 15L)).thenReturn(List.of());

        var response = chat().sendMessage(new SendMessageRequest(USER_ID, CONVERSATION_ID, QUESTION));

        verify(knowledge).searchFromPublicKb(QUESTION);
        verify(knowledge).searchFromUserKb(QUESTION, USER_ID);
        String text = sentPrompt().getInstructions().getLast().getText();
        assertTrue(text.contains("<knowledge_references>"));
        assertTrue(text.contains("使用内网 DNS。"));
        assertTrue(text.contains("DNS 使用 UDP。"));
        assertEquals(List.of(new KnowledgeReference("personal.md", "我的配置"),
                new KnowledgeReference("public.md", "通用规则")), response.references());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void chatKeepsTheOtherKnowledgeSourceWhenOneSearchFails(boolean publicSearchFails) {
        if (publicSearchFails) {
            when(knowledge.searchFromPublicKb(QUESTION)).thenThrow(new IllegalStateException("Qdrant unavailable"));
            when(knowledge.searchFromUserKb(QUESTION, USER_ID)).thenReturn(List.of(PERSONAL_KNOWLEDGE));
        } else {
            when(knowledge.searchFromPublicKb(QUESTION)).thenReturn(List.of(PUBLIC_KNOWLEDGE));
            when(knowledge.searchFromUserKb(QUESTION, USER_ID)).thenThrow(new IllegalStateException("Qdrant unavailable"));
        }

        var response = chat().sendMessage(new SendMessageRequest(USER_ID, CONVERSATION_ID, QUESTION));

        String text = sentPrompt().getInstructions().getLast().getText();
        var reference = publicSearchFails ? new KnowledgeReference("personal.md", "我的配置")
                : new KnowledgeReference("public.md", "通用规则");
        assertTrue(text.contains(reference.source()));
        assertFalse(text.contains(publicSearchFails ? "public.md" : "personal.md"));
        assertEquals(List.of(reference), response.references());
    }

    @Test
    void chatStillSavesAReplyWithRecentDialogueWhenAllRetrievalFails() {
        var unavailable = new IllegalStateException("Embedding unavailable");
        when(knowledge.searchFromPublicKb(QUESTION)).thenThrow(unavailable);
        when(knowledge.searchFromUserKb(QUESTION, USER_ID)).thenThrow(unavailable);
        when(history.isAvailable()).thenReturn(true);
        var previous = new ArrayList<MessageResponse>();
        for (int i = 0; i < 32; i++) {
            long id = i + 10L;
            previous.add(new MessageResponse(id, CONVERSATION_ID, i % 2 == 0 ? "user" : "assistant",
                    "历史消息 " + i, id, MessageStatus.COMPLETED, null, null, null, null));
        }
        when(messages.getModelHistory(USER_ID, CONVERSATION_ID, 1L, 50L)).thenReturn(previous);
        when(history.search(previous.subList(0, 30), QUESTION)).thenThrow(unavailable);

        var response = chat().sendMessage(new SendMessageRequest(USER_ID, CONVERSATION_ID, QUESTION));

        var prompt = sentPrompt().getInstructions();
        assertEquals(32, prompt.size()); // 系统消息 + 最近 15 轮 + 当前问题
        assertEquals(previous.get(2).content(), prompt.get(1).getText());
        assertEquals(previous.getLast().content(), prompt.get(30).getText());
        assertEquals(QUESTION, prompt.getLast().getText());
        assertTrue(response.references().isEmpty());
        verify(messages).saveAssistantMessage(USER_ID, CONVERSATION_ID, USER_MESSAGE.id(), REPLY, null, 0);
    }

    @Test
    void doesNotSwallowBusinessValidationErrors() {
        when(knowledge.searchFromUserKb(QUESTION, USER_ID)).thenThrow(new BusinessException(ResultCode.FORBIDDEN));
        var context = new ChatContextService(messages, Optional.of(knowledge), history);

        var error = assertThrows(BusinessException.class, () -> context.prepare(USER_ID, USER_MESSAGE));

        assertEquals(ResultCode.FORBIDDEN, error.getResultCode());
    }

    @Test
    void preparesContextWithoutKnowledgeWhenDisabled() {
        when(messages.getModelHistory(USER_ID, CONVERSATION_ID, 1L, 15L)).thenReturn(List.of());
        var context = new ChatContextService(messages, Optional.empty(), history).prepare(USER_ID, USER_MESSAGE);

        assertTrue(context.knowledge().isEmpty());
    }

    private ChatService chat() {
        when(messages.saveUserMessage(USER_ID, CONVERSATION_ID, QUESTION)).thenReturn(USER_MESSAGE);
        when(messages.saveAssistantMessage(USER_ID, CONVERSATION_ID, 1L, REPLY, null, 0)).thenReturn(
                new MessageResponse(2L, CONVERSATION_ID, "assistant", REPLY, 2L,
                        MessageStatus.COMPLETED, null, 0, null, null));
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(REPLY)))));
        var context = new ChatContextService(messages, Optional.of(knowledge), history);
        return new ChatService(messages, new AiService(model, new ChatContextBudget(8192)), context);
    }

    private Prompt sentPrompt() {
        var prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        return prompt.getValue();
    }
}
