package com.inshot.hx.myhelper.chat.api.dto;

import java.util.List;

/** 同步返回正文和资料出处；旧标题字段保留为 null，后台标题通过会话列表取得。 */
public record SendMessageResponse(MessageResponse userMessage,
                                  MessageResponse assistantMessage,
                                  List<KnowledgeReference> references,
                                  String conversationTitle,
                                  boolean conversationTitlePending) {
}
