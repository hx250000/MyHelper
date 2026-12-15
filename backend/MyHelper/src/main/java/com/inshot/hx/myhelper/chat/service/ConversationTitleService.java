package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.chat.api.dto.MessageResponse;
import com.inshot.hx.myhelper.chat.persistence.Conversation;
import com.inshot.hx.myhelper.chat.persistence.ConversationRepository;
import com.inshot.hx.myhelper.chat.persistence.MessageRole;
import com.inshot.hx.myhelper.chat.persistence.MessageStatus;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

@Slf4j
@Service
public class ConversationTitleService {

    private static final int MAX_MANUAL_TITLE_LENGTH = 255;

    private final AiService aiService;
    private final Executor executor;
    private final ConversationRepository conversationRepository;

    public ConversationTitleService(AiService aiService,
                             @Qualifier("conversationTitleExecutor") Executor executor, ConversationRepository conversationRepository) {
        this.aiService = aiService;
        this.executor = executor;
        this.conversationRepository = conversationRepository;
    }

    /**
     * 判断当前助手回复是否应触发自动命名：会话存在、未删除，且标题仍是默认的「新对话」，
     * 同时没有序号小于 {@code replySequence} 的已完成助手回复（用户消息不计入）。
     * 入队前和调用模型前各检查一次；这里只判断是否生成，不限制之后写入时能否覆盖现有标题。
     */
    @Transactional(readOnly = true)
    public boolean needsTitle(Long conversationId, long replySequence) {
        return conversationRepository.needsTitle(conversationId, replySequence, Conversation.DEFAULT_TITLE,
                MessageRole.ASSISTANT, MessageStatus.COMPLETED);
    }

    /** 返回是否已接受任务，不等待模型，也不把标题失败传给发送消息的客户端。 */
    boolean enqueue(MessageResponse question, MessageResponse answer) {
        Long id = answer.conversationId();
        try {
            if (!needsTitle(id, answer.sequence())) return false;

            executor.execute(() -> generate(id, answer.sequence(), question.content(), answer.content()));
            return true;
        } catch (RejectedExecutionException exception) {
            log.warn("会话标题任务未入队，conversationId={}, exceptionType={}", id, exception.getClass().getName());
        } catch (RuntimeException exception) {
            log.warn("自动生成会话标题失败，conversationId={}, exceptionType={}", id, exception.getClass().getName());
        }
        return false;
    }

    private void generate(Long id, long replySequence, String question, String answer) {
        try {
            // 排队期间会话可能已改名或删除；模型返回后再由数据库条件更新做最后保护。
            if (!needsTitle(id, replySequence)) return;

            String title = aiService.generateConversationTitle(id, question, answer);
            if (title != null && renameTitle(id, title)) {
                log.info("已保存后台生成的会话标题，conversationId={}", id);
            }

        } catch (RuntimeException exception) {
            log.warn("自动生成会话标题失败，conversationId={}, exceptionType={}", id, exception.getClass().getName());
        }
    }

    @Transactional
    public boolean renameTitle(Long conversationId, String title) {
        log.info("对话{}更名，新名称为{}",conversationId,title);
        return conversationRepository.updateTitle(conversationId, title.strip()) == 1;
    }

    @Transactional
    public String renameTitleManually(Long conversationId, String ownerId, String title) {
        String normalizedTitle = title == null ? "" : title.strip();
        if (normalizedTitle.isEmpty()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "标题不能为空");
        }
        if (normalizedTitle.codePointCount(0, normalizedTitle.length()) > MAX_MANUAL_TITLE_LENGTH) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "标题不能超过 " + MAX_MANUAL_TITLE_LENGTH + " 个字符");
        }

        // 锁只持有到本次改名事务结束，确保归属、删除状态和写入针对同一行。
        Conversation conversation = conversationRepository.findByIdForUpdate(conversationId)
                .filter(existing -> !existing.isDeleted())
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "会话不存在或已删除"));
        if (!conversation.getUser().getId().equals(ownerId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权修改该会话的标题");
        }
        if (!normalizedTitle.equals(conversation.getTitle())
                && conversationRepository.updateTitle(conversationId, normalizedTitle) != 1) {
            throw new BusinessException(ResultCode.CONFLICT, "标题未更新，请重试");
        }
        return normalizedTitle;
    }
}
