package com.inshot.hx.myhelper;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.request.SendMessageRequest;
import com.inshot.hx.myhelper.entity.Conversation;
import com.inshot.hx.myhelper.entity.User;
import com.inshot.hx.myhelper.repository.ConversationRepository;
import com.inshot.hx.myhelper.repository.UserRepository;
import com.inshot.hx.myhelper.service.ChatService;
import com.inshot.hx.myhelper.service.InternalKnowledgeService;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.config.import=",
        "spring.datasource.url=jdbc:h2:mem:application-context;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.model.embedding=none",
        "myhelper.knowledge.enabled=false",
        "spring.ai.openai.api-key=test-key",
        "spring.ai.openai.base-url=http://localhost:9999/v1/",
        "spring.ai.openai.chat.model=test-model"
})
class MyHelperApplicationTests {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ChatService chatService;

    @Autowired
    private ConversationRepository conversations;

    @Autowired
    private UserRepository users;

    @MockitoBean
    private ChatModel model;

    @Test
    void loadsChatWithKnowledgeDisabledAndWithoutEmbeddingBeans() {
        assertNotNull(context.getBean(ChatService.class));
        assertTrue(context.getBeansOfType(InternalKnowledgeService.class).isEmpty());
        assertTrue(context.getBeansOfType(VectorStore.class).isEmpty());
        assertTrue(context.getBeansOfType(QdrantClient.class).isEmpty());
        assertTrue(context.getBeansOfType(EmbeddingModel.class).isEmpty());
    }

    @Test
    void concurrentSendIsRejectedWhileDatabaseBusyFlagIsSet() throws Exception {
        var request = newChatRequest("busy-success");
        var modelStarted = new CountDownLatch(1);
        var finishModel = new CountDownLatch(1);
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            modelStarted.countDown();
            assertTrue(finishModel.await(10, TimeUnit.SECONDS));
            return modelReply();
        });

        assertFalse(isBusy(request));
        try (var executor = Executors.newSingleThreadExecutor()) {
            var firstSend = executor.submit(() -> chatService.sendMessage(request));
            try {
                assertTrue(modelStarted.await(10, TimeUnit.SECONDS));
                assertTrue(isBusy(request));
                var conflict = assertThrows(BusinessException.class, () -> chatService.sendMessage(request));
                assertEquals(ResultCode.CONFLICT, conflict.getResultCode());
                assertTrue(isBusy(request));
            } finally {
                finishModel.countDown();
            }
            assertNotNull(firstSend.get(10, TimeUnit.SECONDS));
        }
        assertFalse(isBusy(request));
    }

    @Test
    void modelFailureReleasesDatabaseBusyFlagSoNextSendCanProceed() {
        var request = newChatRequest("busy-failure");
        when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("model unavailable"))
                .thenReturn(modelReply());

        var failure = assertThrows(BusinessException.class, () -> chatService.sendMessage(request));
        assertEquals(ResultCode.AI_UNAVAILABLE, failure.getResultCode());
        assertFalse(isBusy(request));

        assertNotNull(chatService.sendMessage(request));
        assertFalse(isBusy(request));
    }

    private SendMessageRequest newChatRequest(String userId) {
        var user = users.saveAndFlush(new User(userId, userId));
        var conversation = conversations.saveAndFlush(new Conversation(user));
        return new SendMessageRequest(userId, conversation.getId(), "测试问题");
    }

    private boolean isBusy(SendMessageRequest request) {
        return conversations.findById(request.conversationId()).orElseThrow().isBusy();
    }

    private ChatResponse modelReply() {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("测试回复"))));
    }
}
