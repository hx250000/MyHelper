package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.chat.api.dto.MessageResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
public class ConversationHistorySearchService {

    private static final int MAX_RESULTS = 5;
    private static final double SIMILARITY_THRESHOLD = 0.6;

    private final Optional<EmbeddingModel> embeddingModel;
    private final HistoryEmbeddingCache embeddingCache;

    public ConversationHistorySearchService(Optional<EmbeddingModel> embeddingModel, HistoryEmbeddingCache embeddingCache) {
        this.embeddingModel = embeddingModel;
        this.embeddingCache = embeddingCache;
    }

    /** 仅检查是否注入了 EmbeddingModel，不发起请求，也不保证上游服务可达。 */
    public boolean isAvailable() {
        return embeddingModel.isPresent();
    }

    /** 搜索对话历史中与 query 语义相似的问答轮次，返回匹配的轮次内容 */
    public List<Document> search(List<MessageResponse> history, String query) {
        if (history.isEmpty()) {
            return List.of();
        }
        if (history.size() % 2 != 0) {
            throw new IllegalArgumentException("对话历史必须由完整问答组成");
        }

        var rounds = new ArrayList<HistoryRound>(history.size() / 2);
        for (int i = 0; i < history.size(); i += 2) {
            var question = history.get(i);
            var answer = history.get(i + 1);
            if (!"user".equals(question.role()) || !"assistant".equals(answer.role())) {
                throw new IllegalArgumentException("对话历史必须按 user、assistant 顺序组成");
            }
            rounds.add(new HistoryRound(question.sequence(),
                    new HistoryEmbeddingCache.Turn(answer.id(),
                            "用户：\n" + question.content() + "\n助手：\n" + answer.content())));
        }

        var model = embeddingModel.orElseThrow(
                () -> new IllegalStateException("历史语义检索需要配置 embedding 模型"));
        var embeddings = embeddingCache.embed(model, query, rounds.stream().map(HistoryRound::turn).toList());

        float[] queryEmbedding = embeddings.getFirst();
        var matches = new ArrayList<ScoredRound>(rounds.size());
        for (int i = 0; i < rounds.size(); i++) {
            var round = rounds.get(i);
            double similarity = SimpleVectorStore.EmbeddingMath.cosineSimilarity(
                    queryEmbedding, embeddings.get(i + 1));
            if (similarity >= SIMILARITY_THRESHOLD) {
                matches.add(new ScoredRound(round, similarity));
            }
        }

        var results = matches.stream()
                .sorted(Comparator.comparingDouble(ScoredRound::similarity).reversed()
                        .thenComparingLong(match -> match.round().sequence()))
                .limit(MAX_RESULTS)
                .map(match -> new Document(match.round().turn().text()))
                .toList();
        log.info("历史语义检索完成：候选轮数={}, 匹配轮数={}", rounds.size(), results.size());
        return results;
    }

    private record HistoryRound(long sequence, HistoryEmbeddingCache.Turn turn) {
    }

    private record ScoredRound(HistoryRound round, double similarity) {
    }
}
