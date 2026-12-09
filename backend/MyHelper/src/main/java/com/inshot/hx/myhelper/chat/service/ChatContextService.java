package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.chat.api.dto.MessageResponse;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.service.InternalKnowledgeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

/** 为已保存的用户问题准备对话历史和检索资料，不构建 Prompt 或调用聊天模型。 */
@Slf4j
@Service
public class ChatContextService {

    private static final int MAX_MODEL_HISTORY_ROUNDS = 15;
    private static final long MAX_HISTORY_SEARCH_ROUNDS = 50;
    private static final int RECENT_HISTORY_ROUNDS = 1;

    private final MessageService messageService;
    private final Optional<InternalKnowledgeService> internalKnowledgeService;
    private final ConversationHistorySearchService historySearchService;

    public ChatContextService(MessageService messageService, Optional<InternalKnowledgeService> internalKnowledgeService,
                              ConversationHistorySearchService historySearchService) {
        this.messageService = messageService;
        this.internalKnowledgeService = internalKnowledgeService;
        this.historySearchService = historySearchService;
    }

    public ChatContext prepare(String userId, MessageResponse userMessage) {
        long conversationId = userMessage.conversationId();
        String question = userMessage.content();
        HistorySearchResult history = searchHistory(userId, userMessage);
        List<Document> knowledge = searchKnowledge(userId, conversationId, question);
        return new ChatContext(history.dialogueHistory(), knowledge, history.references());
    }

    private HistorySearchResult searchHistory(String userId, MessageResponse userMessage) {
        long conversationId = userMessage.conversationId();
        String question = userMessage.content();
        boolean semanticSearchAvailable = historySearchService.isAvailable();
        // 未配置 embedding 时直接读取普通聊天所需的轮次，无需为语义检索多读历史。
        long historyRounds = semanticSearchAvailable ? MAX_HISTORY_SEARCH_ROUNDS : MAX_MODEL_HISTORY_ROUNDS;
        List<MessageResponse> dialogueHistory = messageService.getModelHistory(
                userId, conversationId, userMessage.sequence(), historyRounds);
        int recentMessageStart = dialogueHistory.size() - RECENT_HISTORY_ROUNDS * 2;
        // 只检索较早的轮次，最近的完整问答仍作为普通对话消息。
        if (semanticSearchAvailable && recentMessageStart > 0) {
            var historyReferences = tryRetrieve(conversationId, "历史语义检索",
                    () -> historySearchService.search(dialogueHistory.subList(0, recentMessageStart), question));
            // 检索成功但没有命中仍属正常；只有检索报错才走回退。
            if (historyReferences.isPresent()) {
                return new HistorySearchResult(dialogueHistory.subList(recentMessageStart, dialogueHistory.size()),
                        historyReferences.get());
            }
            // 已配置 embedding，但本次调用失败：复用已读取的历史，不再查库。
            int fallbackStart = Math.max(0, dialogueHistory.size() - MAX_MODEL_HISTORY_ROUNDS * 2);
            return new HistorySearchResult(dialogueHistory.subList(fallbackStart, dialogueHistory.size()), List.of());
        } else if (!semanticSearchAvailable && !dialogueHistory.isEmpty()) {
            log.info("未配置 embedding，保留最近{}轮对话历史，不进行语义检索", MAX_MODEL_HISTORY_ROUNDS);
        }
        return new HistorySearchResult(dialogueHistory, List.of());
    }

    private List<Document> searchKnowledge(String userId, long conversationId, String question) {
        return internalKnowledgeService.map(service -> {
            var publicHits = tryRetrieve(conversationId, "公共知识库检索", () -> service.searchFromPublicKb(question))
                    .orElseGet(List::of);
            var personalHits = tryRetrieve(conversationId, "个人知识库检索", () -> service.searchFromUserKb(question, userId))
                    .orElseGet(List::of);
            // 知识库资料共用一份 Prompt 预算，优先尝试纳入个人资料。
            var knowledge = new ArrayList<>(personalHits);
            knowledge.addAll(publicHits);
            log.info("对话{}知识库检索结果，公共{}条，个人{}条",
                    conversationId, publicHits.size(), personalHits.size());
            return List.copyOf(knowledge);
        }).orElseGet(List::of);
    }

    /** 仅在聊天流程中降级可选检索；知识库管理、业务校验和取消仍按原有方式报错。 */
    private static Optional<List<Document>> tryRetrieve(long conversationId, String stage,
                                                         Supplier<List<Document>> retrieval) {
        try {
            return Optional.of(retrieval.get());
        } catch (RuntimeException exception) {
            if (exception.getCause() instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (Thread.currentThread().isInterrupted() || exception instanceof CancellationException
                    || (exception instanceof BusinessException business && business.getResultCode().httpStatus().is4xxClientError())) {
                throw exception;
            }
            // 上游异常可能携带请求正文或凭据，仅记录类型。
            log.warn("{}失败，跳过本次检索：conversationId={}, exceptionType={}",
                    stage, conversationId, exception.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private record HistorySearchResult(List<MessageResponse> dialogueHistory, List<Document> references) {
    }

    public record ChatContext(List<MessageResponse> dialogueHistory, List<Document> knowledge,
                              List<Document> historyReferences) {
    }
}
