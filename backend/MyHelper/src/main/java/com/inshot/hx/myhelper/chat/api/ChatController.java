package com.inshot.hx.myhelper.chat.api;

import com.inshot.hx.myhelper.chat.api.dto.SendMessageRequest;
import com.inshot.hx.myhelper.chat.api.dto.SendMessageResponse;
import com.inshot.hx.myhelper.chat.service.ChatService;
import com.inshot.hx.myhelper.chat.service.dto.SendMessageCommand;
import com.inshot.hx.myhelper.common.api.ApiResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static com.inshot.hx.myhelper.config.SessionAuthInterceptor.AUTHENTICATED_USER_ID;

/** 正式聊天写入入口；MessageController 只提供历史查询。 */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping(value = "/send", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<SendMessageResponse> send(@RequestAttribute(AUTHENTICATED_USER_ID) String userId,
                                                 @RequestBody SendMessageRequest request) {
        return ApiResponse.success(chatService.sendMessage(
                new SendMessageCommand(
                        userId,
                        request.conversationId(),
                        request.content(),
                        request.fileIds()
                )
        ));
    }
}
