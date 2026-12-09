package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.chat.api.dto.ConversationListResponse;
import com.inshot.hx.myhelper.chat.api.dto.ConversationResponse;
import com.inshot.hx.myhelper.chat.api.dto.CreateConversationRequest;
import com.inshot.hx.myhelper.chat.persistence.Conversation;
import com.inshot.hx.myhelper.chat.persistence.ConversationRepository;
import com.inshot.hx.myhelper.chat.persistence.MessageRole;
import com.inshot.hx.myhelper.chat.persistence.MessageStatus;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Slf4j
@Service
public class ConversationService {

    private final ConversationRepository conversationRepository;
    private final UserRepository userRepository;

    public ConversationService(ConversationRepository conversationRepository,
                               UserRepository userRepository) {
        this.conversationRepository = conversationRepository;
        this.userRepository = userRepository;
    }

    /** 用短事务抢占会话，提交后才开始处理消息。 */
    @Transactional
    public void acquireChat(Long conversationId, String userId) {
        if (userId == null || userId.isBlank() || userId.strip().length() > 16) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "用户 ID 必须为 1 到 16 个字符");
        }
        var conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "会话不存在"));
        if (!conversation.getUser().getId().equals(userId.strip())) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权访问该会话");
        }
        if (conversation.isDeleted()) {
            throw new BusinessException(ResultCode.NOT_FOUND, "会话已删除");
        }
        if (conversationRepository.acquireChat(conversationId) == 0) {
            log.warn("发送消息失败：该会话上一轮回复尚未完成，拒绝并发发送，userId={}, conversationId={}",
                    userId, conversationId);
            throw new BusinessException(ResultCode.CONFLICT, "本轮对话未完成，请等待对话完成后发送");
        }
    }

    @Transactional
    public void releaseChat(Long conversationId) {
        conversationRepository.releaseChat(conversationId);
    }

    /** 只为尚未命名且没有更早已完成回复的会话生成标题。 */
    @Transactional(readOnly = true)
    public boolean needsTitle(Long conversationId, long replySequence) {
        return conversationRepository.needsTitle(conversationId, replySequence, Conversation.DEFAULT_TITLE,
                MessageRole.ASSISTANT, MessageStatus.COMPLETED);
    }

    @Transactional
    public boolean saveGeneratedTitle(Long conversationId, String title) {
        return conversationRepository.updateDefaultTitle(conversationId, Conversation.DEFAULT_TITLE, title) == 1;
    }

    @Transactional
    public ConversationResponse createConversation(CreateConversationRequest request) {
        if (request == null || request.getUserId() == null || request.getUserId().isBlank()) {
            log.warn("创建会话失败：请求对象为 null 或用户 ID 为空、空白，requestPresent={}", request != null);
            throw new BusinessException(ResultCode.BAD_REQUEST, "用户 ID 不能为空");
        }
        String userId = request.getUserId().strip();
        if (userId.length() > 16) {
            log.warn("创建会话失败：用户 ID 超过 16 个字符，userIdLength={}", userId.length());
            throw new BusinessException(ResultCode.BAD_REQUEST, "用户 ID 不能超过 16 个字符");
        }
        // String modelName = normalizeOptionalText(request.getModelName(), 100, "模型名称");

        // 暂未接入登录：显式传入已存在的用户 ID，不创建占位用户，也不接受客户端实体。
  
        var user = userRepository.findById(userId)
                .orElseThrow(() -> {
                    log.warn("创建会话失败：用户不存在，userId={}", userId);
                    return new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
                });
        Conversation conversation = new Conversation(user);
        log.info("用户{}创建新会话{}", userId, conversation.getId());
        // if (title != null) {
        //     conversation.setTitle(title);
        // }
        // conversation.setModelName(modelName);

        // 在事务内刷新并转换 DTO，确保 ID 和审计时间已生成，不暴露关联 User。
        return ConversationResponse.from(conversationRepository.saveAndFlush(conversation));
    }
    
    @Transactional(readOnly = true)
    public ConversationListResponse getMyConversation(String userId) {
        var user = userRepository.findById(userId)
                .orElseThrow(() -> {
                    log.warn("查询会话列表失败：用户不存在，userId={}", userId);
                    return new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
                });
        List<ConversationResponse> conversations = conversationRepository.findConversationByUser_Id(userId)
                .stream()
                .map(ConversationResponse::from)
                .toList();
        return new ConversationListResponse(user.getUsername(), conversations);
    }

    private String normalizeOptionalText(String value, int maxLength, String fieldName) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.strip();
        if (normalized.length() > maxLength) {
            log.warn("会话字段校验失败：字段超出长度上限，fieldName={}, actualLength={}, maxLength={}",
                    fieldName, normalized.length(), maxLength);
            throw new BusinessException(ResultCode.BAD_REQUEST,
                    fieldName + "不能超过 " + maxLength + " 个字符");
        }
        return normalized;
    }
}
