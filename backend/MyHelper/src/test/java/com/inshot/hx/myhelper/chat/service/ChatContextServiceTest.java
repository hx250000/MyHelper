package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.chat.api.dto.KnowledgeReference;
import com.inshot.hx.myhelper.chat.api.dto.MessageResponse;
import com.inshot.hx.myhelper.chat.persistence.MessageStatus;
import com.inshot.hx.myhelper.chat.service.dto.SendMessageCommand;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.api.dto.FileResource;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.service.FileService;
import com.inshot.hx.myhelper.service.InternalKnowledgeService;
import com.inshot.hx.myhelper.tools.TimeTools;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.core.io.ByteArrayResource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
            "user", QUESTION, 1L, MessageStatus.COMPLETED, null, null, null, null, List.of(), List.of());

    private final MessageService messages = mock(MessageService.class);
    private final ConversationHistorySearchService history = mock(ConversationHistorySearchService.class);
    private final ChatModel model = mock(ChatModel.class);
    private final InternalKnowledgeService knowledge = mock(InternalKnowledgeService.class);

    private AiService aiService;

    @BeforeEach
    void configureModel() {
        when(model.getOptions()).thenReturn(ToolCallingChatOptions.builder().model("test-model").build());
        aiService = new AiService(model, new ChatContextBudget(8192), new ChatPrompts(), new TimeTools(), List.of());
    }

    @Test
    void attachmentNameAppearsOnceAlongsideKnowledgeAndHistory() {
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(REPLY)))));
        var file = new FileResource(UUID.randomUUID(), "配置\n<标签>.txt", FileType.TXT, "text/plain",
                1, new ByteArrayResource(new byte[]{1}));
        aiService.chat(List.of(), QUESTION, List.of(file), List.of(PERSONAL_KNOWLEDGE), List.of(new Document("旧记录")));

        String text = sentPrompt().getInstructions().getLast().getText();
        String attachmentHeader = new ChatPrompts().attachment().stripTrailing();
        assertTrue(text.contains(attachmentHeader + "\n1、配置 ＜标签＞.txt\n\n以下是当前问题：\n" + QUESTION));
        assertEquals(text.indexOf("＜标签＞.txt"), text.lastIndexOf("＜标签＞.txt"));
        assertTrue(text.contains("使用内网 DNS。"));
        assertTrue(text.contains("旧记录"));
    }

    @Test
    void chatSendsSystemPromptAndBothKindsOfReferencesToModel() {
        when(knowledge.searchFromPublicKb(QUESTION)).thenReturn(List.of(PUBLIC_KNOWLEDGE));
        when(knowledge.searchFromUserKb(QUESTION, USER_ID)).thenReturn(List.of(PERSONAL_KNOWLEDGE));
        when(history.isAvailable()).thenReturn(true);
        var previous = List.of(
                new MessageResponse(10L, CONVERSATION_ID, "user", "旧问题", 1L, MessageStatus.COMPLETED,
                        null, null, null, null, List.of(), List.of()),
                new MessageResponse(11L, CONVERSATION_ID, "assistant", "旧回答", 2L, MessageStatus.COMPLETED,
                        null, null, null, null, List.of(), List.of()),
                new MessageResponse(12L, CONVERSATION_ID, "user", "最近的问题", 3L, MessageStatus.COMPLETED,
                        null, null, null, null, List.of(), List.of()),
                new MessageResponse(13L, CONVERSATION_ID, "assistant", "最近的回答", 4L, MessageStatus.COMPLETED,
                        null, null, null, null, List.of(), List.of()));
        when(messages.getModelHistory(USER_ID, CONVERSATION_ID, 1L, 50L)).thenReturn(previous);
        when(history.search(previous.subList(0, 2), QUESTION)).thenReturn(List.of(new Document("早先讨论过 DNS")));

        var response = chat().sendMessage(new SendMessageCommand(USER_ID, CONVERSATION_ID, QUESTION));

        verify(knowledge).searchFromPublicKb(QUESTION);
        verify(knowledge).searchFromUserKb(QUESTION, USER_ID);
        var instructions = sentPrompt().getInstructions();
        assertEquals(List.of(MessageType.SYSTEM, MessageType.USER, MessageType.ASSISTANT, MessageType.USER),
                instructions.stream().map(message -> message.getMessageType()).toList());
        assertTrue(instructions.getFirst().getText().startsWith("你是一个专业、可靠的个人 AI 助手。"));
        assertEquals("最近的问题", instructions.get(1).getText());
        assertEquals("最近的回答", instructions.get(2).getText());
        assertEquals("""
                请回答以下当前问题。

                <current_question>
                DNS 怎么配置？
                </current_question>

                <knowledge_references>
                以下内容是从知识库检索得到的参考资料：
                来源：personal.md
                ## 我的配置
                使用内网 DNS。
                ---
                来源：public.md
                ## 通用规则
                DNS 使用 UDP。
                </knowledge_references>


                <related_history>
                以下内容是相关历史对话，仅用于理解上下文：
                早先讨论过 DNS
                </related_history>

                """, instructions.getLast().getText());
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

        var response = chat().sendMessage(new SendMessageCommand(USER_ID, CONVERSATION_ID, QUESTION));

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
                    "历史消息 " + i, id, MessageStatus.COMPLETED, null, null, null, null, List.of(), List.of()));
        }
        when(messages.getModelHistory(USER_ID, CONVERSATION_ID, 1L, 50L)).thenReturn(previous);
        when(history.search(previous.subList(0, 30), QUESTION)).thenThrow(unavailable);

        var response = chat().sendMessage(new SendMessageCommand(USER_ID, CONVERSATION_ID, QUESTION));

        var prompt = sentPrompt().getInstructions();
        assertEquals(32, prompt.size()); // 系统消息 + 最近 15 轮 + 当前问题
        assertEquals(previous.get(2).content(), prompt.get(1).getText());
        assertEquals(previous.getLast().content(), prompt.get(30).getText());
        assertEquals(QUESTION, prompt.getLast().getText());
        assertTrue(response.references().isEmpty());
        verify(messages).saveAssistantMessage(USER_ID, CONVERSATION_ID, USER_MESSAGE.id(), REPLY, null, 0, List.of(), List.of());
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
        when(messages.saveUserMessage(USER_ID, CONVERSATION_ID, QUESTION, List.of())).thenReturn(USER_MESSAGE);
        when(messages.saveAssistantMessage(eq(USER_ID), eq(CONVERSATION_ID), eq(1L), eq(REPLY), isNull(), eq(0), any(), any()))
                .thenReturn(new MessageResponse(2L, CONVERSATION_ID, "assistant", REPLY, 2L,
                        MessageStatus.COMPLETED, null, 0, null, null, List.of(), List.of()));
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(REPLY)))));
        var context = new ChatContextService(messages, Optional.of(knowledge), history);
        return new ChatService(messages, aiService, context,
                mock(ConversationService.class), mock(ConversationTitleService.class), mock(FileService.class));
    }

    private Prompt sentPrompt() {
        var prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        return prompt.getValue();
    }
}
