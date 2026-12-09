package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.chat.api.dto.MessageResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

@Slf4j
@Service
class ConversationTitleService {

    private final ConversationService conversations;
    private final AiService aiService;
    private final Executor executor;

    ConversationTitleService(ConversationService conversations, AiService aiService,
                             @Qualifier("conversationTitleExecutor") Executor executor) {
        this.conversations = conversations;
        this.aiService = aiService;
        this.executor = executor;
    }

    /** 返回是否已接受任务，不等待模型，也不把标题失败传给发送消息的客户端。 */
    boolean enqueue(MessageResponse question, MessageResponse answer) {
        Long id = answer.conversationId();
        try {
            if (!conversations.needsTitle(id, answer.sequence())) return false;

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
            if (!conversations.needsTitle(id, replySequence)) return;

            String title = aiService.generateConversationTitle(id, question, answer);
            if (title != null && conversations.saveGeneratedTitle(id, title)) {
                log.info("已保存后台生成的会话标题，conversationId={}", id);
            }
        } catch (RuntimeException exception) {
            log.warn("自动生成会话标题失败，conversationId={}, exceptionType={}", id, exception.getClass().getName());
        }
    }
}
