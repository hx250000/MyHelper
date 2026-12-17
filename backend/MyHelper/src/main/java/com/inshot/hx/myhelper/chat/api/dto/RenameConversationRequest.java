package com.inshot.hx.myhelper.chat.api.dto;

import lombok.Data;

@Data
public class RenameConversationRequest {
    private Long conversationId;
    private String newName;
}
