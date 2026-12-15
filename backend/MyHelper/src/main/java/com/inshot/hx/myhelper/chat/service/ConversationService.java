package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.chat.api.dto.ConversationListResponse;
import com.inshot.hx.myhelper.chat.api.dto.ConversationResponse;
import com.inshot.hx.myhelper.chat.api.dto.CreateConversationRequest;
import com.inshot.hx.myhelper.chat.api.dto.DeleteConversationResponse;
import com.inshot.hx.myhelper.chat.persistence.Conversation;
import com.inshot.hx.myhelper.chat.persistence.ConversationRepository;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.entity.User;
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
        // 与软删除串行执行，避免把检查后刚被删除的会话误判为正在处理。
        var conversation = conversationRepository.findByIdForUpdate(conversationId)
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

    // 释放会话锁
    @Transactional
    public void releaseChat(Long conversationId) {
        conversationRepository.releaseChat(conversationId);
    }

    @Transactional
    public ConversationResponse createConversation(CreateConversationRequest request) {
        if (request == null || request.getUserId() == null || request.getUserId().isBlank()) {
            log.warn("创建会话失败：请求对象为 null 或用户 ID 为空、空白，requestPresent={}", request != null);
            throw new BusinessException(ResultCode.BAD_REQUEST, "用户 ID 不能为空");
        }
        String userId = request.getUserId().strip();
        // String modelName = normalizeOptionalText(request.getModelName(), 100, "模型名称");

        // 暂未接入登录：显式传入已存在的用户 ID，不创建占位用户，也不接受客户端实体。
  
        User user = userRepository.findById(userId)
                .orElseThrow(() -> {
                    log.warn("创建会话失败：用户不存在，userId={}", userId);
                    return new BusinessException(ResultCode.NOT_FOUND, "用户不存在");
                });
        Conversation conversation = new Conversation(user);
        log.info("用户{}创建新会话{}", userId, conversation.getId());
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
        List<ConversationResponse> conversations = conversationRepository.findByUser_IdAndDeletedFalse(userId)
                .stream()
                .map(ConversationResponse::from)
                .toList();
        return new ConversationListResponse(user.getUsername(), conversations);
    }

    @Transactional
    public DeleteConversationResponse deleteConversation(long conversationId, String userId) {
        // 锁住与发送抢占相同的行，直到删除标记提交。
        Conversation conversation = conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "会话不存在"));
        if (!conversation.getUser().getId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权删除该会话");
        }
        if (conversation.isBusy()) {
            throw new BusinessException(ResultCode.CONFLICT, "会话正在处理消息，请等待回复完成后再删除");
        }

        // 受事务管理的实体会在提交时写入；已删除的会话重复请求仍返回成功。
        conversation.setDeleted(true);
        return new DeleteConversationResponse(
                conversation.getId(),
                conversation.getUser().getId(),
                conversation.getTitle(),
                conversation.getModelName()
        );
    }

}
