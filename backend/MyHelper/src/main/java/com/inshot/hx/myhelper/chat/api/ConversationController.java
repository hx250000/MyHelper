package com.inshot.hx.myhelper.chat.api;

import com.inshot.hx.myhelper.chat.api.dto.*;
import com.inshot.hx.myhelper.chat.service.ConversationService;
import com.inshot.hx.myhelper.chat.service.ConversationTitleService;
import com.inshot.hx.myhelper.common.api.ApiResponse;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import static com.inshot.hx.myhelper.config.SessionAuthInterceptor.AUTHENTICATED_USER_ID;

@RestController
@RequestMapping("/api/conversation")
public class ConversationController {

    private final ConversationService conversationService;
    private final ConversationTitleService conversationTitleService;

    public ConversationController(ConversationService conversationService,
                                  ConversationTitleService conversationTitleService) {
        this.conversationService = conversationService;
        this.conversationTitleService = conversationTitleService;
    }

    @PostMapping(value = "/new", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<ConversationResponse> createConversation(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId) {
        return ApiResponse.success(conversationService.createConversation(userId));
    }

    @PostMapping(value = "/rename")
    public ApiResponse<String> renameConversation(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId,
            @RequestBody RenameConversationRequest request) {
        return ApiResponse.success(conversationTitleService.renameTitleManually(
                request.getConversationId(), userId, request.getNewName()
        ));
    }

    @PostMapping(value = "/delete")
    public ApiResponse<DeleteConversationResponse> deleteConversation(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId,
            @RequestBody DeleteConversationRequest request) {
        var conversationId = request.conversationId();
        if (conversationId == null || conversationId < 1) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "会话 ID 必须为正整数");
        }
        return ApiResponse.success(conversationService.deleteConversation(conversationId, userId));
    }

    @GetMapping("/my")
    public ApiResponse<ConversationListResponse> getMyConversation(
            @RequestAttribute(AUTHENTICATED_USER_ID) String userId) {
        return ApiResponse.success(conversationService.getMyConversation(userId));
    }
}
