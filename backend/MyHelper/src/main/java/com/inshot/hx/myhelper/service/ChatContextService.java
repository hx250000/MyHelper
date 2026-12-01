package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.dto.response.MessageResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/** 为已保存的用户问题准备对话历史和检索资料，不构建 Prompt 或调用聊天模型。 */
@Slf4j
@Service
public class ChatContextService {

    private static final long MAX_MODEL_HISTORY_ROUNDS = 15;
    private static final long MAX_HISTORY_SEARCH_ROUNDS = 100;
    private static final int RECENT_HISTORY_ROUNDS = 1;

    private final MessageService messageService;
    private final Optional<InternalKnowledgeService> internalKnowledgeService;
    private final Optional<PersistentKnowledgeService> persistentKnowledgeService;
    private final ConversationHistorySearchService historySearchService;

    public ChatContextService(MessageService messageService, Optional<InternalKnowledgeService> internalKnowledgeService,
                              Optional<PersistentKnowledgeService> persistentKnowledgeService,
                              ConversationHistorySearchService historySearchService) {
        this.messageService = messageService;
        this.internalKnowledgeService = internalKnowledgeService;
        this.persistentKnowledgeService = persistentKnowledgeService;
        this.historySearchService = historySearchService;
    }

    public ChatContext prepare(String userId, MessageResponse userMessage) {
        long conversationId = userMessage.conversationId();
        String question = userMessage.content();
        boolean semanticSearchAvailable = historySearchService.isAvailable();
        long historyRounds = semanticSearchAvailable ? MAX_HISTORY_SEARCH_ROUNDS : MAX_MODEL_HISTORY_ROUNDS;
        List<MessageResponse> dialogueHistory = messageService.getModelHistory(
                userId, conversationId, userMessage.sequence(), historyRounds);

        List<Document> historyReferences = List.of();
        int recentMessageStart = dialogueHistory.size() - RECENT_HISTORY_ROUNDS * 2;
        if (semanticSearchAvailable && recentMessageStart > 0) {
            historyReferences = historySearchService.search(dialogueHistory.subList(0, recentMessageStart), question);
            dialogueHistory = dialogueHistory.subList(recentMessageStart, dialogueHistory.size());
        } else if (!semanticSearchAvailable && !dialogueHistory.isEmpty()) {
            log.info("未配置 embedding，保留最近{}轮对话历史，不进行语义检索", MAX_MODEL_HISTORY_ROUNDS);
        }
        List<Document> knowledgePersistent = searchKnowledgePersistent(userId, conversationId, question);
        //List<Document> knowledge = searchKnowledge(conversationId, question);
        return new ChatContext(dialogueHistory, knowledgePersistent, historyReferences);
    }

    private List<Document> searchKnowledge(long conversationId, String question) {
        return internalKnowledgeService.map(service -> {
            var results = service.search(question);
            log.info("对话{}已完成知识库检索，检索到{}条相关知识", conversationId, results.size());
            return results;
        }).orElseGet(List::of);
    }

    private List<Document> searchKnowledgePersistent(String userId, long conversationId, String question) {
        return persistentKnowledgeService.map(service -> {
            var results = service.search(userId, question);
            log.info("对话{}已完成知识库检索，检索到{}条相关知识", conversationId, results.size());
            return results;
        }).orElseGet(List::of);
    }
    
    public record ChatContext(List<MessageResponse> dialogueHistory, List<Document> knowledge,
                              List<Document> historyReferences) {
    }
}
