package com.inshot.hx.myhelper;

import com.inshot.hx.myhelper.chat.persistence.Conversation;
import com.inshot.hx.myhelper.chat.persistence.ConversationRepository;
import com.inshot.hx.myhelper.entity.User;
import com.inshot.hx.myhelper.repository.UserRepository;
import com.inshot.hx.myhelper.service.InternalKnowledgeService;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static com.inshot.hx.myhelper.config.SessionAuthInterceptor.SESSION_USER_ID;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.config.import=",
        "spring.datasource.url=jdbc:h2:mem:knowledge-context;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.model.embedding=none",
        "spring.ai.openai.api-key=test-key",
        "spring.ai.openai.base-url=http://localhost:9999/v1/",
        "spring.ai.openai.chat.model=test-model",
        "spring.ai.vectorstore.qdrant.host=localhost",
        "spring.ai.vectorstore.qdrant.port=6334",
        "spring.ai.vectorstore.qdrant.collection-name=test-knowledge",
        "spring.ai.vectorstore.qdrant.initialize-schema=false",
        "myhelper.knowledge.enabled=true",
        "myhelper.knowledge.upload-enabled=false"
})
class KnowledgeEnabledApplicationTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private UserRepository users;

    @Autowired
    private ConversationRepository conversations;

    @MockitoBean
    private QdrantClient qdrantClient;

    @MockitoBean
    private EmbeddingModel embeddingModel;

    @MockitoBean
    private ChatModel model;

    @MockitoSpyBean
    private InternalKnowledgeService knowledge;

    @Test
    void loadsTheQdrantStoreAndKnowledgeServiceWhenEnabled() {
        assertNotNull(context.getBean(QdrantVectorStore.class));
        assertNotNull(context.getBean(InternalKnowledgeService.class));
    }

    @Test
    void keepsReferenceFilenamesInHistoryWithoutSearchingAgain() throws Exception {
        String userId = "kb-reader";
        String question = "怎么配置？";
        var conversation = new Conversation(users.saveAndFlush(new User(userId, userId)));
        conversation.setTitle("知识库测试"); // 不触发后台标题生成
        long conversationId = conversations.saveAndFlush(conversation).getId();

        String filename = "网络 & DNS+.md";
        var ownSource = Map.<String, Object>of("source", filename);
        doReturn(List.of(new Document("# 网络\n## DNS\n### 首选设置\n内网 DNS。", ownSource),
                new Document("## 备用设置\n备用 DNS。", ownSource))).when(knowledge).searchFromUserKb(question, userId);
        doReturn(List.of(new Document("## 公共指南\n默认 DNS。", Map.of("source", "README.md")),
                new Document("超出预算。".repeat(2000), Map.of("source", "超长手册.md"))))
                .when(knowledge).searchFromPublicKb(question);
        when(model.getOptions()).thenReturn(ToolCallingChatOptions.builder().model("test-model").build());
        when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("配置说明")))));
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        var session = new MockHttpSession();
        session.setAttribute(SESSION_USER_ID, userId);

        mvc.perform(post("/api/chat/send").session(session).header("X-Requested-With", "XMLHttpRequest")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                        {"conversationId":%d,"content":"%s"}
                        """.formatted(conversationId, question)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userMessage.referenceSources").isEmpty())
                .andExpect(jsonPath("$.data.assistantMessage.referenceSources.length()").value(2))
                .andExpect(jsonPath("$.data.assistantMessage.referenceSources[0]").value(filename))
                .andExpect(jsonPath("$.data.assistantMessage.referenceSources[1]").value("README.md"))
                .andExpect(jsonPath("$.data.references.length()").value(3))
                .andExpect(jsonPath("$.data.references[0].sectionTitle").value("首选设置"));

        mvc.perform(get("/api/messages/history").session(session)
                        .param("conversationId", Long.toString(conversationId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].referenceSources").isEmpty())
                .andExpect(jsonPath("$.data[1].referenceSources.length()").value(2))
                .andExpect(jsonPath("$.data[1].referenceSources[0]").value(filename))
                .andExpect(jsonPath("$.data[1].referenceSources[1]").value("README.md"));
        verify(knowledge).searchFromUserKb(question, userId);
        verify(knowledge).searchFromPublicKb(question);
    }
}
