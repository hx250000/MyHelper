package com.inshot.hx.myhelper.tools;

import com.inshot.hx.myhelper.file.api.dto.FileResource;
import org.springframework.ai.chat.model.ToolContext;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** 每次正式发送独享，身份和附件均由服务端提供，不作为模型的工具参数。 */
public final class ChatToolContext {
    private static final String KEY = ChatToolContext.class.getName();

    private final String userId;
    private final long conversationId;
    private final List<FileResource> attachments;
    private final LinkedHashSet<UUID> generatedFileIds = new LinkedHashSet<>();

    public ChatToolContext(String userId, long conversationId, List<FileResource> attachments) {
        if (userId == null || userId.isBlank() || conversationId < 1) {
            throw new IllegalArgumentException("工具上下文需要有效的用户和会话");
        }
        this.userId = userId;
        this.conversationId = conversationId;
        this.attachments = List.copyOf(attachments);
    }

    public Map<String, Object> asMap() {
        return Map.of(KEY, this);
    }

    public static ChatToolContext from(ToolContext context) {
        if (context == null || !(context.getContext().get(KEY) instanceof ChatToolContext chat)) {
            throw new IllegalStateException("当前请求缺少聊天工具上下文");
        }
        return chat;
    }

    public String userId() {
        return userId;
    }

    public long conversationId() {
        return conversationId;
    }

    /** 与模型收到的附件清单顺序一致。 */
    public List<FileResource> attachments() {
        return attachments;
    }

    /** 工具在文件生成并入库成功后登记，重复登记保留首次顺序。 */
    public synchronized void addGeneratedFile(UUID fileId) {
        generatedFileIds.add(Objects.requireNonNull(fileId));
    }

    public synchronized List<UUID> generatedFileIds() {
        return List.copyOf(generatedFileIds);
    }
}
