package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.dto.response.MessageResponse;
import com.inshot.hx.myhelper.entity.Conversation;
import com.inshot.hx.myhelper.entity.Message;
import com.inshot.hx.myhelper.entity.User;
import com.inshot.hx.myhelper.entity.enums.MessageRole;
import com.inshot.hx.myhelper.entity.enums.MessageStatus;
import com.inshot.hx.myhelper.repository.ConversationRepository;
import com.inshot.hx.myhelper.repository.HistoryTurnEmbeddingRepository;
import com.inshot.hx.myhelper.repository.MessageRepository;
import com.inshot.hx.myhelper.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@DataJpaTest(showSql = false, properties = {
        "spring.datasource.url=jdbc:h2:mem:history-embedding-cache;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class HistoryEmbeddingCachePersistenceTest {

    @Autowired private HistoryTurnEmbeddingRepository cacheRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private UserRepository userRepository;

    private Conversation conversation;

    @BeforeEach
    void saveConversation() {
        var user = userRepository.saveAndFlush(new User(UUID.randomUUID().toString().substring(0, 16),
                UUID.randomUUID().toString()));
        conversation = conversationRepository.saveAndFlush(new Conversation(user));
    }

    @Test
    void newServiceInstancesUseCommittedVectorsAndOnlyEmbedNewTurns() {
        var first = saveTurn(1, "称呼", "我是小林");
        var second = saveTurn(3, "路由", "使用最长前缀");
        var model = model("test-model", "https://embedding.test/v1", 2);

        assertEquals(List.of("用户：\n称呼\n助手：\n我是小林"), texts(search(model, "1").search(first, "问题一")));
        assertTrue(cacheRepository.existsById(first.getLast().id()));
        assertFalse(cacheRepository.existsById(second.getLast().id()));

        var bothTurns = List.of(first.getFirst(), first.getLast(), second.getFirst(), second.getLast());
        var orderedTexts = List.of("用户：\n称呼\n助手：\n我是小林", "用户：\n路由\n助手：\n使用最长前缀");
        assertEquals(orderedTexts, texts(search(model, "1").search(bothTurns, "问题二")));
        assertEquals(orderedTexts, texts(search(model, "1").search(bothTurns, "问题三")));
        assertTrue(cacheRepository.existsById(second.getLast().id()));
        verify(model).embed(List.of("问题一", orderedTexts.getFirst()));
        verify(model).embed(List.of("问题二", orderedTexts.getLast()));
        verify(model).embed(List.of("问题三"));

        messageRepository.deleteById(first.getLast().id());
        assertFalse(cacheRepository.existsById(first.getLast().id()));
        assertTrue(cacheRepository.existsById(second.getLast().id()));
    }

    @Test
    void contentModelEndpointAndCacheVersionChangesInvalidateTheSameCacheRow() {
        var history = saveTurn(1, "问题", "旧回答");
        long id = history.getLast().id();
        var original = model("model-a", "https://embedding.test/v1", 2);
        search(original, "1").search(history, "初次查询");
        String initialFingerprint = fingerprint(id);

        var reply = messageRepository.findById(id).orElseThrow();
        reply.setContent("新回答");
        var edited = List.of(history.getFirst(), toResponse(messageRepository.saveAndFlush(reply)));
        search(original, "1").search(edited, "编辑后查询");
        verify(original).embed(List.of("编辑后查询", "用户：\n问题\n助手：\n新回答"));
        String editedFingerprint = fingerprint(id);
        assertNotEquals(initialFingerprint, editedFingerprint);

        var renamed = model("model-b", "https://embedding.test/v1", 2);
        search(renamed, "1").search(edited, "换模型");
        verify(renamed).embed(List.of("换模型", "用户：\n问题\n助手：\n新回答"));
        String renamedFingerprint = fingerprint(id);
        assertNotEquals(editedFingerprint, renamedFingerprint);

        var newEndpoint = model("model-b", "https://another-embedding.test/v1", 2);
        search(newEndpoint, "1").search(edited, "换地址");
        verify(newEndpoint).embed(List.of("换地址", "用户：\n问题\n助手：\n新回答"));
        String newEndpointFingerprint = fingerprint(id);
        assertNotEquals(renamedFingerprint, newEndpointFingerprint);

        search(newEndpoint, "2").search(edited, "提版本");
        verify(newEndpoint).embed(List.of("提版本", "用户：\n问题\n助手：\n新回答"));
        assertNotEquals(newEndpointFingerprint, fingerprint(id));
    }

    @Test
    void repairsAVectorIfTheProviderDimensionChangesBehindTheSameModelName() {
        var history = saveTurn(1, "问题", "回答");
        search(model("same-name", "https://embedding.test/v1", 2), "1").search(history, "查询");
        var larger = model("same-name", "https://embedding.test/v1", 3);

        assertEquals(List.of("用户：\n问题\n助手：\n回答"), texts(search(larger, "1").search(history, "重新查询")));
        search(larger, "1").search(history, "再查询");
        assertEquals(3 * Float.BYTES, cacheRepository.findById(history.getLast().id()).orElseThrow().getEmbedding().length);
        verify(larger).embed(List.of("重新查询"));
        verify(larger).embed(List.of("用户：\n问题\n助手：\n回答"));
        verify(larger).embed(List.of("再查询"));
        verify(larger, atLeastOnce()).getOptions();
        verifyNoMoreInteractions(larger);
    }

    @Test
    void changingConfiguredEndpointInvalidatesVectorsEvenIfTheModelOptionsOmitIt() {
        var history = saveTurn(1, "问题", "回答");
        var model = model("same-name", null, 2);
        var first = new HistoryEmbeddingCache(cacheRepository, "1", "https://first.test/v1");
        var second = new HistoryEmbeddingCache(cacheRepository, "1", "https://second.test/v1");
        new ConversationHistorySearchService(Optional.of(model), first).search(history, "初次查询");
        new ConversationHistorySearchService(Optional.of(model), second).search(history, "更换地址后查询");

        verify(model).embed(List.of("初次查询", "用户：\n问题\n助手：\n回答"));
        verify(model).embed(List.of("更换地址后查询", "用户：\n问题\n助手：\n回答"));
    }

    private ConversationHistorySearchService search(OpenAiEmbeddingModel model, String version) {
        return new ConversationHistorySearchService(Optional.of(model),
                new HistoryEmbeddingCache(cacheRepository, version, "https://embedding.test/v1"));
    }

    private String fingerprint(long id) {
        return cacheRepository.findById(id).orElseThrow().getInputFingerprint();
    }

    private List<MessageResponse> saveTurn(long sequence, String question, String answer) {
        var user = messageRepository.saveAndFlush(new Message(conversation, MessageRole.USER, sequence, question));
        var reply = new Message(conversation, MessageRole.ASSISTANT, sequence + 1, answer);
        reply.setReplyTo(user);
        reply.setStatus(MessageStatus.COMPLETED);
        return List.of(toResponse(user), toResponse(messageRepository.saveAndFlush(reply)));
    }

    private MessageResponse toResponse(Message message) {
        return new MessageResponse(message.getId(), conversation.getId(), message.getRole().getValue(), message.getContent(),
                message.getSequence(), message.getStatus(), null, null, null, null);
    }

    private static List<String> texts(List<Document> documents) {
        return documents.stream().map(Document::getText).toList();
    }

    private static OpenAiEmbeddingModel model(String name, String url, int dimensions) {
        var model = mock(OpenAiEmbeddingModel.class);
        when(model.getOptions()).thenReturn(OpenAiEmbeddingOptions.builder().model(name).baseUrl(url).build());
        when(model.embed(anyList())).thenAnswer(call -> {
            List<String> inputs = call.getArgument(0);
            return inputs.stream().map(input -> {
                var vector = new float[dimensions];
                vector[0] = 1;
                return vector;
            }).toList();
        });
        return model;
    }
}
