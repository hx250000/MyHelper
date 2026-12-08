package com.inshot.hx.myhelper;

import org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// KnowledgeAiConfig imports Qdrant only when the knowledge feature is enabled.
@SpringBootApplication(exclude = QdrantVectorStoreAutoConfiguration.class)
public class MyHelperApplication {

	public static void main(String[] args) {
		SpringApplication.run(MyHelperApplication.class, args);
	}

}
