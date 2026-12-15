package com.inshot.hx.myhelper.chat.api;

import com.inshot.hx.myhelper.chat.api.dto.*;
import com.inshot.hx.myhelper.chat.service.ConversationService;
import com.inshot.hx.myhelper.chat.service.ConversationTitleService;
import com.inshot.hx.myhelper.common.api.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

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

    @PostMapping(value = "/new",consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
            )
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<ConversationResponse> createConversation(
            @RequestBody CreateConversationRequest request) {
        return ApiResponse.success(conversationService.createConversation(request));
    }

    @PostMapping(value = "/rename")
    public ApiResponse<String> renameConversation(
            @RequestBody RenameConversationRequest renameConversationRequest
            ){
        return ApiResponse.success(conversationTitleService.renameTitleManually(
                renameConversationRequest.getConversationId(),
                renameConversationRequest.getUserId(),
                renameConversationRequest.getNewName()
        ));
    }

    @PostMapping(value = "/delete")
    public ApiResponse<DeleteConversationResponse> deleteConversation(
            @RequestBody DeleteConversationRequest deleteConversationRequest
            ){
        return ApiResponse.success(conversationService.deleteConversation(
                deleteConversationRequest.conversationId(),
                deleteConversationRequest.userId()
        ));
    }
    
    @GetMapping("/my") 
    public ApiResponse<ConversationListResponse> getMyConversation(@RequestParam String userId) {
        return ApiResponse.success(conversationService.getMyConversation(userId));
    }
    
}
