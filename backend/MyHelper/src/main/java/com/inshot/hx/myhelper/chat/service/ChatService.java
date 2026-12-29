package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.chat.api.dto.KnowledgeReference;
import com.inshot.hx.myhelper.chat.api.dto.MessageResponse;
import com.inshot.hx.myhelper.chat.api.dto.SendMessageResponse;
import com.inshot.hx.myhelper.chat.service.dto.SendMessageCommand;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.service.FileService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Slf4j
@Service
public class ChatService {

    private final MessageService messageService;
    private final AiService aiService;
    private final ChatContextService chatContextService;
    private final ConversationService conversationService;
    private final ConversationTitleService titleService;
    private final FileService fileService;

    ChatService(MessageService messageService, AiService aiService, ChatContextService chatContextService,
                ConversationService conversationService, ConversationTitleService titleService, FileService fileService) {
        this.messageService = messageService;
        this.aiService = aiService;
        this.chatContextService = chatContextService;
        this.conversationService = conversationService;
        this.titleService = titleService;
        this.fileService = fileService;
    }

    /** 单轮同步发送；数据库操作各自提交，模型调用期间不持有数据库事务。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SendMessageResponse sendMessage(SendMessageCommand request) {
        var conversationId = request.conversationId();
        if (conversationId == null || conversationId < 1) {
            log.warn("发送消息失败：会话 ID 必须为正整数，userId={}, conversationId={}",
                    request.userId(), conversationId);
            throw new BusinessException(ResultCode.BAD_REQUEST, "会话 ID 必须为正整数");
        }

        conversationService.acquireChat(conversationId, request.userId());//锁定当前会话
        log.info("对话{}进入处理中", conversationId);
        try {
            return processMessage(request);
        } finally {
            conversationService.releaseChat(conversationId);
            log.info("对话{}处理结束，已释放处理中状态", conversationId);
        }
    }

    private SendMessageResponse processMessage(SendMessageCommand request) {
        var conversationId = request.conversationId();
        var userId = request.userId();
        var userContent = request.content();
        log.info("对话：{}，用户：{}发送消息，开始生成回复", conversationId, userId);

        aiService.validateQuestion(userContent);
        List<UUID> fileIds = request.fileIds() == null ? List.of() : request.fileIds();

        // 先持久化当前问题，再以其序号为截止点读取此前已完成的问答。
        MessageResponse userMessage = messageService.saveUserMessage(userId, conversationId, userContent, fileIds);
        // 准备历史消息和知识库
        var context = chatContextService.prepare(userId, userMessage);
        // 重新获取文件资源
        var resources = fileService.getFileResources(
                userId,
                fileIds
        );
        // 对话
        var chatResult = aiService.chat(conversationId, context.dialogueHistory(), userContent, resources,
                context.knowledge(), context.historyReferences());
        var aiResponse = chatResult.response();
        var referenceSources = chatResult.references().stream().map(KnowledgeReference::source).distinct().toList();
        var assistantMessage = messageService.saveAssistantMessage(userId, conversationId, userMessage.id(),
                aiResponse.reply(), aiResponse.model(),
                aiResponse.usage() == null ? 0 : aiResponse.usage().completionTokens(), referenceSources);
        log.info("对话{}已完成AI回复，回复ID={}", conversationId, assistantMessage.id());
        boolean titlePending = titleService.enqueue(userMessage, assistantMessage);
        return new SendMessageResponse(userMessage, assistantMessage, chatResult.references(), null, titlePending);
    }
}
