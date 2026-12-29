package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.chat.api.dto.MessageAttachment;
import com.inshot.hx.myhelper.chat.persistence.Conversation;
import com.inshot.hx.myhelper.chat.persistence.Message;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.file.persistence.FileStatus;
import com.inshot.hx.myhelper.file.persistence.MessageFile;
import com.inshot.hx.myhelper.file.persistence.MessageFileRepository;
import com.inshot.hx.myhelper.file.persistence.StoredFile;
import com.inshot.hx.myhelper.file.persistence.StoredFileRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 由 MessageService 在校验会话权限后、同一事务内调用。 */
@Service
@RequiredArgsConstructor
class MessageAttachmentService {

    private final StoredFileRepository files;
    private final MessageFileRepository links;

    List<MessageAttachment> attach(Message message, List<UUID> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) return List.of();
        if (fileIds.stream().anyMatch(java.util.Objects::isNull) || new HashSet<>(fileIds).size() != fileIds.size()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "附件 ID 不能为空或重复");
        }

        var conversation = message.getConversation();
        var byId = files.findByUserAndFileIdIn(conversation.getUser(), fileIds)
                .stream().collect(Collectors.toMap(StoredFile::getFileId, Function.identity()));
        var attachments = new ArrayList<MessageFile>(fileIds.size());
        for (var id : fileIds) {
            var file = byId.get(id);
            if (file == null || file.getStatus() != FileStatus.READY) {
                throw new BusinessException(ResultCode.BAD_REQUEST, "附件不存在或不可用");
            }
            try {
                attachments.add(new MessageFile(message, file, attachments.size() + 1));
            } catch (IllegalArgumentException e) {
                throw new BusinessException(ResultCode.BAD_REQUEST, e.getMessage());
            }
        }
        links.saveAll(attachments);
        return attachments.stream().map(MessageAttachment::from).toList();
    }

    Map<Long, List<MessageAttachment>> forHistory(Conversation conversation) {
        return links.findForHistory(conversation).stream()
                .filter(link -> link.getFile().getStatus() == FileStatus.READY)
                .collect(Collectors.groupingBy(link -> link.getMessage().getId(),
                        Collectors.mapping(MessageAttachment::from, Collectors.toList())));
    }
}
