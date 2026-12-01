package com.inshot.hx.myhelper.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.request.SendMessageRequest;
import com.inshot.hx.myhelper.dto.response.MessageResponse;
import com.inshot.hx.myhelper.dto.response.SendMessageResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class ChatService {

    private final MessageService messageService;
    private final AiService aiService;
    private final ChatContextService chatContextService;

    private final Set<Long> busyConversations = ConcurrentHashMap.newKeySet();

    @Autowired
    public ChatService(MessageService messageService, AiService aiService, ChatContextService chatContextService) {
        this.messageService = messageService;
        this.aiService = aiService;
        this.chatContextService = chatContextService;
    }

    /** 兼容直接构造调用方；Spring 使用独立注入的上下文服务。 */
    public ChatService(MessageService messageService, AiService aiService,
                       Optional<KnowledgeService> knowledgeService,
                       ConversationHistorySearchService historySearchService) {
        this(messageService, aiService, new ChatContextService(messageService, knowledgeService, historySearchService));
    }

    /** 单轮同步发送；数据库操作各自提交，模型调用期间不持有数据库事务。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SendMessageResponse sendMessage(SendMessageRequest request) {
        var conversationId = request.conversationId();
        if (conversationId == null || conversationId < 1) {
            log.warn("发送消息失败：会话 ID 必须为正整数，userId={}, conversationId={}",
                    request.userId(), conversationId);
            throw new BusinessException(ResultCode.BAD_REQUEST, "会话 ID 必须为正整数");
        }

        if (!busyConversations.add(conversationId)) {
            log.warn("发送消息失败：该会话上一轮回复尚未完成，拒绝并发发送，userId={}, conversationId={}",
                    request.userId(), conversationId);
            throw new BusinessException(ResultCode.CONFLICT, "本轮对话未完成，请等待对话完成后发送");
        }
        log.info("对话{}进入处理中", conversationId);
        try {
            return processMessage(request);
        } finally {
            busyConversations.remove(conversationId);
            log.info("对话{}处理结束，已释放处理中状态", conversationId);
        }
    }

    private SendMessageResponse processMessage(SendMessageRequest request) {
        var conversationId = request.conversationId();
        var userId = request.userId();
        var userContent = request.content();
        log.info("对话：{}，用户：{}发送消息，开始生成回复", conversationId, userId);

        aiService.validateQuestion(userContent);

        // 先持久化当前问题，再以其序号为截止点读取此前已完成的问答。
        MessageResponse userMessage = messageService.saveUserMessage(userId, conversationId, userContent);
        var context = chatContextService.prepare(userId, userMessage);

        var chatResult = aiService.chat(context.dialogueHistory(), userContent,
                context.knowledge(), context.historyReferences());
        var aiResponse = chatResult.response();
        var assistantMessage = messageService.saveAssistantMessage(userId, conversationId, userMessage.id(),
                aiResponse.reply(), aiResponse.model(),
                aiResponse.usage() == null ? 0 : aiResponse.usage().completionTokens());
        log.info("对话{}已完成AI回复，回复ID={}", conversationId, assistantMessage.id());
        return new SendMessageResponse(userMessage, assistantMessage, chatResult.references());
    }
}
