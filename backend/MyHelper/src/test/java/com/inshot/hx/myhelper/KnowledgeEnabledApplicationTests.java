package com.inshot.hx.myhelper;

import com.inshot.hx.myhelper.service.InternalKnowledgeService;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertNotNull;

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
        "spring.ai.vectorstore.qdrant.initialize-schema=false",
        "myhelper.knowledge.enabled=true",
        "myhelper.knowledge.upload-enabled=false"
})
class KnowledgeEnabledApplicationTests {

    @Autowired
    private ApplicationContext context;

    @MockitoBean
    private QdrantClient qdrantClient;

    @MockitoBean
    private EmbeddingModel embeddingModel;

    @Test
    void loadsTheQdrantStoreAndKnowledgeServiceWhenEnabled() {
        assertNotNull(context.getBean(QdrantVectorStore.class));
        assertNotNull(context.getBean(InternalKnowledgeService.class));
    }
}
