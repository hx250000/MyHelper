package com.inshot.hx.myhelper;

import com.inshot.hx.myhelper.chat.persistence.Conversation;
import com.inshot.hx.myhelper.chat.persistence.ConversationRepository;
import com.inshot.hx.myhelper.chat.service.ChatService;
import com.inshot.hx.myhelper.chat.service.ConversationTitleService;
import com.inshot.hx.myhelper.chat.service.MessageService;
import com.inshot.hx.myhelper.chat.service.dto.SendMessageCommand;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.entity.User;
import com.inshot.hx.myhelper.file.persistence.FileRelationType;
import com.inshot.hx.myhelper.file.persistence.FileSource;
import com.inshot.hx.myhelper.file.persistence.FileType;
import com.inshot.hx.myhelper.file.persistence.StoredFile;
import com.inshot.hx.myhelper.file.persistence.StoredFileRepository;
import com.inshot.hx.myhelper.repository.UserRepository;
import com.inshot.hx.myhelper.service.InternalKnowledgeService;
import com.inshot.hx.myhelper.tools.ChatToolContext;
import com.inshot.hx.myhelper.tools.FileGenerationTool;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.inshot.hx.myhelper.config.SessionAuthInterceptor.SESSION_USER_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.config.import=",
        "spring.datasource.url=jdbc:h2:mem:application-context;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.model.embedding=none",
        "myhelper.knowledge.enabled=false",
        "spring.ai.openai.api-key=test-key",
        "spring.ai.openai.base-url=http://localhost:9999/v1/",
        "spring.ai.openai.chat.model=test-model"
})
@Import(MyHelperApplicationTests.TestFileTool.class)
class MyHelperApplicationTests {

    @TempDir
    static Path storageRoot;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) {
        registry.add("myhelper.files.storage-dir", () -> storageRoot.toString());
    }

    private static final OpenAiChatOptions MODEL_OPTIONS = OpenAiChatOptions.builder()
            .baseUrl("http://localhost:9999/v1/").model("test-model").maxTokens(512).build();

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ChatService chatService;

    @Autowired
    private MessageService messages;

    @Autowired
    private ConversationTitleService conversationTitles;

    @Autowired
    private ConversationRepository conversations;

    @Autowired
    private UserRepository users;

    @Autowired
    private StoredFileRepository files;

    @Autowired
    @Qualifier("conversationTitleExecutor")
    private ThreadPoolTaskExecutor titleExecutor;

    @MockitoBean
    private ChatModel model;

    @BeforeEach
    void configureModelOptions() {
        when(model.getOptions()).thenReturn(MODEL_OPTIONS);
    }

    @AfterEach
    void awaitTitleJobs() throws Exception {
        // 专用执行器只有一个线程，屏障结束时此前入队的任务都已处理完。
        titleExecutor.submit(() -> {}).get(10, TimeUnit.SECONDS);
    }

    @Test
    void loadsChatWithKnowledgeDisabledAndWithoutEmbeddingBeans() {
        assertNotNull(context.getBean(ChatService.class));
        assertTrue(context.getBeansOfType(InternalKnowledgeService.class).isEmpty());
        assertTrue(context.getBeansOfType(VectorStore.class).isEmpty());
        assertTrue(context.getBeansOfType(QdrantClient.class).isEmpty());
        assertTrue(context.getBeansOfType(EmbeddingModel.class).isEmpty());
    }

    @Test
    void retainsChatHttpRoutes() {
        var mappings = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        var registered = mappings.getHandlerMethods().keySet().stream()
                .flatMap(mapping -> mapping.getMethodsCondition().getMethods().stream()
                        .flatMap(method -> mapping.getPatternValues().stream().map(path -> method.name() + " " + path)))
                .toList();

        for (String route : List.of("POST /api/chat/send", "POST /api/conversation/new", "POST /api/conversation/rename",
                "POST /api/conversation/delete",
                "GET /api/conversation/my", "GET /api/messages/history", "POST /api/ai/chat/nomemory")) {
            assertTrue(registered.contains(route), () -> "缺少聊天接口：" + route);
        }
    }

    @Test
    void noMemoryChatPreservesLiteralInputAndResponseMetadata() throws Exception {
        var output = new Generation(new AssistantMessage("测试回复"),
                ChatGenerationMetadata.builder().finishReason("STOP").build());
        var metadata = ChatResponseMetadata.builder().id("reply-1").model("actual-model")
                .usage(new DefaultUsage(20, 7, 27)).build();
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(output), metadata));

        MockMvcBuilders.webAppContextSetup(context).build()
                .perform(post("/api/ai/chat/nomemory").contentType(MediaType.APPLICATION_JSON).content("""
                        {"message":"解释 {name} 和 {{value}}"}
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reply").value("测试回复"))
                .andExpect(jsonPath("$.data.id").value("reply-1"))
                .andExpect(jsonPath("$.data.model").value("actual-model"))
                .andExpect(jsonPath("$.data.finishReason").value("stop"))
                .andExpect(jsonPath("$.data.usage.promptTokens").value(20))
                .andExpect(jsonPath("$.data.usage.completionTokens").value(7))
                .andExpect(jsonPath("$.data.usage.totalTokens").value(27));

        var sent = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(sent.capture());
        assertEquals(2, sent.getValue().getInstructions().size());
        assertEquals("解释 {name} 和 {{value}}", sent.getValue().getInstructions().getLast().getText());
        var options = assertInstanceOf(OpenAiChatOptions.class, sent.getValue().getOptions());
        assertThat(options.getToolContext()).isNullOrEmpty();
        assertThat(options.getToolCallbacks()).extracting(callback -> callback.getToolDefinition().name())
                .doesNotContain("exportFiles");
    }

    @ParameterizedTest
    @CsvSource(textBlock = """
            现在几点？, getNowDate, {}, Asia/Shanghai
            纽约现在几点？, getTimeByZone, '{"zoneId":"America/New_York"}', America/New_York
            """)
    void chatExecutesRequestedTimeToolAndSavesOnlyTheFinalAnswer(
            String question, String tool, String arguments, String expectedZone) {
        var request = newChatRequest(tool);
        var conversation = conversations.findById(request.conversationId()).orElseThrow();
        conversation.setTitle("时区查询");
        conversations.saveAndFlush(conversation);
        var toolCall = new AssistantMessage.ToolCall("time-1", "function", tool, arguments);
        var toolRequest = AssistantMessage.builder().content("").toolCalls(List.of(toolCall)).build();
        when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(toolRequest))), modelReply("时间查询完成"));

        var result = chatService.sendMessage(new SendMessageCommand(
                request.userId(), request.conversationId(), question));

        var sent = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(sent.capture());
        var firstOptions = assertInstanceOf(OpenAiChatOptions.class, sent.getAllValues().getFirst().getOptions());
        assertThat(firstOptions.getToolCallbacks()).extracting(callback -> callback.getToolDefinition().name())
                .contains("getNowDate", "getTimeByZone");
        var followUp = sent.getAllValues().getLast().getInstructions();
        var response = assertInstanceOf(ToolResponseMessage.class, followUp.getLast()).getResponses().getFirst();
        assertEquals("time-1", response.id());
        assertEquals(tool, response.name());
        assertThat(response.responseData()).contains(expectedZone, "UTC");
        assertEquals("时间查询完成", result.assistantMessage().content());
        assertThat(messages.getHistoryForUser(request.userId(), request.conversationId()))
                .extracting(message -> message.content()).containsExactly(question, "时间查询完成");
    }

    @Test
    void manualRenameSavesAndReturnsTheTrimmedTitle() {
        var request = newChatRequest("rename-owner");

        assertEquals("手动标题", conversationTitles.renameTitleManually(
                request.conversationId(), request.userId(), "  手动标题  "));
        assertEquals("手动标题", conversations.findById(request.conversationId()).orElseThrow().getTitle());
        assertEquals("手动标题", conversationTitles.renameTitleManually(
                request.conversationId(), request.userId(), "手动标题"));
    }

    @Test
    void manualRenameRejectsInvalidTitles() {
        var request = newChatRequest("rename-invalid");

        for (String invalidTitle : new String[]{null, " \t ", "长".repeat(256)}) {
            var error = assertThrows(BusinessException.class, () -> conversationTitles.renameTitleManually(
                    request.conversationId(), request.userId(), invalidTitle));
            assertEquals(ResultCode.BAD_REQUEST, error.getResultCode());
        }
        assertEquals(Conversation.DEFAULT_TITLE, conversations.findById(request.conversationId()).orElseThrow().getTitle());
    }

    @Test
    void manualRenameRequiresAnExactOwnerId() {
        var request = newChatRequest("rename-exact");

        for (String wrongOwnerId : new String[]{null, " ", "other-user", " " + request.userId() + " "}) {
            var error = assertThrows(BusinessException.class, () -> conversationTitles.renameTitleManually(
                    request.conversationId(), wrongOwnerId, "新标题"));
            assertEquals(ResultCode.FORBIDDEN, error.getResultCode());
        }
        assertEquals(Conversation.DEFAULT_TITLE, conversations.findById(request.conversationId()).orElseThrow().getTitle());
    }

    @Test
    void manualRenameReturnsNotFoundForMissingOrDeletedConversations() {
        var request = newChatRequest("rename-deleted");

        for (Long missingId : new Long[]{null, Long.MAX_VALUE}) {
            var error = assertThrows(BusinessException.class,
                    () -> conversationTitles.renameTitleManually(missingId, request.userId(), "新标题"));
            assertEquals(ResultCode.NOT_FOUND, error.getResultCode());
        }

        var conversation = conversations.findById(request.conversationId()).orElseThrow();
        conversation.setDeleted(true);
        conversations.saveAndFlush(conversation);

        var missing = assertThrows(BusinessException.class,
                () -> conversationTitles.renameTitleManually(request.conversationId(), request.userId(), "新标题"));
        assertEquals(ResultCode.NOT_FOUND, missing.getResultCode());
        assertEquals(Conversation.DEFAULT_TITLE, conversations.findById(request.conversationId()).orElseThrow().getTitle());
    }

    @Test
    void manualRenameEndpointForbidsChangingAnotherUsersConversation() throws Exception {
        var owner = newChatRequest("rename-http-own");
        var other = users.saveAndFlush(new User("rename-http-peer", "rename-http-peer"));
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();

        mvc.perform(chatPost("/api/conversation/rename", other.getId()).content("""
                {"conversationId": %d, "newName": "新标题"}
                """.formatted(owner.conversationId())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ResultCode.FORBIDDEN.code()));

        assertEquals(Conversation.DEFAULT_TITLE, conversations.findById(owner.conversationId()).orElseThrow().getTitle());
    }

    @Test
    void deleteRejectsMissingOrInvalidParameters() throws Exception {
        var owner = newChatRequest("delete-invalid");
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();

        for (String body : List.of("{}", "{\"conversationId\":null}", "{\"conversationId\":0}",
                "{\"conversationId\":-1}", "{\"conversationId\":\"not-an-id\"}")) {
            mvc.perform(chatPost("/api/conversation/delete", owner.userId()).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(ResultCode.BAD_REQUEST.code()));
        }
        assertFalse(conversations.findById(owner.conversationId()).orElseThrow().isDeleted());
    }

    @Test
    void deleteDistinguishesMissingConversationFromWrongOwner() throws Exception {
        var owner = newChatRequest("delete-owner");
        var other = users.saveAndFlush(new User("delete-peer", "delete-peer"));
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();

        mvc.perform(deleteConversationRequest(Long.MAX_VALUE, owner.userId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(ResultCode.NOT_FOUND.code()));
        mvc.perform(deleteConversationRequest(owner.conversationId(), other.getId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ResultCode.FORBIDDEN.code()));
        assertFalse(conversations.findById(owner.conversationId()).orElseThrow().isDeleted());
    }

    @Test
    void conversationListReturnsOnlyTheUsersNonDeletedConversations() throws Exception {
        var removed = newChatRequest("list-filter");
        var owner = users.findById(removed.userId()).orElseThrow();
        var retained = conversations.saveAndFlush(new Conversation(owner));
        newChatRequest("list-other-user");
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();

        mvc.perform(get("/api/conversation/my").session(sessionFor(owner.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.conversations.length()").value(2));
        mvc.perform(deleteConversationRequest(removed.conversationId(), owner.getId()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/conversation/my").session(sessionFor(owner.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.conversations.length()").value(1))
                .andExpect(jsonPath("$.data.conversations[0].id").value(retained.getId()));
    }

    @Test
    void sendAndHistoryKeepOrderedAttachmentsOnTheExactQuestion() throws Exception {
        var request = newChatRequest("files-owner");
        var id = request.conversationId();
        var user = request.userId();
        var first = readyFile(user, "甲.pdf", FileSource.UPLOAD);
        var second = readyFile(user, "乙.pdf", FileSource.UPLOAD);
        Files.writeString(storageRoot.resolve(first.getStorageKey()), "%PDF-A");
        Files.writeString(storageRoot.resolve(second.getStorageKey()), "%PDF-B");
        messages.saveUserMessage(user, id, "没有附件");
        when(model.call(any(Prompt.class))).thenReturn(modelReply());
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();

        mvc.perform(chatPost("/api/chat/send", user).content("""
                {"conversationId":%d,"content":"记录附件","fileIds":["%s","%s"]}
                """.formatted(id, second.getFileId(), first.getFileId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userMessage.attachments.length()").value(2))
                .andExpect(jsonPath("$.data.userMessage.attachments[0].fileId").value(second.getFileId().toString()))
                .andExpect(jsonPath("$.data.userMessage.attachments[0].relationType").value("INPUT"))
                .andExpect(jsonPath("$.data.userMessage.attachments[0].storageKey").doesNotExist())
                .andExpect(jsonPath("$.data.userMessage.attachments[1].sortOrder").value(2))
                .andExpect(jsonPath("$.data.userMessage.content").value("记录附件"))
                .andExpect(jsonPath("$.data.assistantMessage.attachments").isEmpty());

        awaitTitleJobs();
        var sent = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(sent.capture());
        var current = (UserMessage) sent.getAllValues().getFirst().getInstructions().getLast();
        var title = (UserMessage) sent.getAllValues().getLast().getInstructions().getLast();
        assertTrue(title.getMedia().isEmpty());
        assertFalse(title.getText().contains("乙.pdf"));
        assertTrue(current.getText().contains("1、乙.pdf\n2、甲.pdf\n\n记录附件"));
        assertEquals(2, current.getMedia().size());
        assertEquals("%PDF-B", new String(current.getMedia().get(0).getDataAsByteArray(), StandardCharsets.UTF_8));
        assertEquals("%PDF-A", new String(current.getMedia().get(1).getDataAsByteArray(), StandardCharsets.UTF_8));

        mvc.perform(get("/api/messages/history").session(sessionFor(user)).param("conversationId", id.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].attachments").isEmpty())
                .andExpect(jsonPath("$.data[1].attachments[0].originalName").value("乙.pdf"))
                .andExpect(jsonPath("$.data[1].attachments[1].fileId").value(first.getFileId().toString()))
                .andExpect(jsonPath("$.data[2].attachments").isEmpty());

        second.markDeleted();
        files.saveAndFlush(second);
        var history = messages.getHistoryForUser(user, id);
        assertEquals(1, history.get(1).attachments().size());
        assertEquals(first.getFileId(), history.get(1).attachments().getFirst().fileId());
    }

    @Test
    void invalidAttachmentRollsBackTheWholeQuestionBeforeCallingTheModel() throws Exception {
        var request = newChatRequest("files-invalid");
        var id = request.conversationId();
        var user = request.userId();
        var other = users.saveAndFlush(new User("file-peer", "file-peer"));
        var valid = readyFile(user, "资料.pdf", FileSource.UPLOAD);
        var foreign = readyFile(other.getId(), "其他用户.pdf", FileSource.UPLOAD);
        var deleted = readyFile(user, "已删除.pdf", FileSource.UPLOAD);
        deleted.markDeleted();
        files.saveAndFlush(deleted);
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();

        for (var invalid : List.of(valid.getFileId(), foreign.getFileId(), deleted.getFileId(), UUID.randomUUID())) {
            mvc.perform(chatPost("/api/chat/send", user).content("""
                    {"conversationId":%d,"content":"记录附件","fileIds":["%s","%s"]}
                    """.formatted(id, valid.getFileId(), invalid)))
                    .andExpect(status().isBadRequest());
            assertFalse(isBusy(request));
            assertTrue(messages.getHistoryForUser(user, id).isEmpty());
        }
        verify(model, never()).call(any(Prompt.class));
    }

    /** 测试工具只创建文件元数据，走真实的 Spring AI 工具调度和消息关联。 */
    static class TestFileTool implements FileGenerationTool {
        @Autowired UserRepository users;
        @Autowired StoredFileRepository files;

        @Tool(description = "登记测试生成的文件")
        public String exportFiles(ToolContext context) {
            var chat = ChatToolContext.from(context);
            var owner = users.findById(chat.userId()).orElseThrow();
            var original = chat.attachments().getFirst().originalName();
            UUID report = save(owner, "报告-" + original);
            chat.addGeneratedFile(report);
            chat.addGeneratedFile(save(owner, "摘要-" + original));
            chat.addGeneratedFile(report);
            return "成功";
        }

        private UUID save(User owner, String name) {
            var file = new StoredFile(owner, name, UUID.randomUUID().toString(), FileType.PDF,
                    "application/pdf", 100, FileSource.GENERATED);
            file.markReady();
            return files.saveAndFlush(file).getFileId();
        }
    }

    @Test
    void fileToolOutputsAreBoundOnlyToTheCurrentReply() throws Exception {
        var request = newChatRequest("tool-files");
        var user = request.userId();
        var id = request.conversationId();
        conversationTitles.renameTitleManually(id, user, "文件测试");
        var input = readyFile(user, "原稿.pdf", FileSource.UPLOAD);
        Files.writeString(storageRoot.resolve(input.getStorageKey()), "%PDF-A");
        var call = new AssistantMessage.ToolCall("export-1", "function", "exportFiles", "{}");
        var toolRequest = AssistantMessage.builder().content("").toolCalls(List.of(call)).build();
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(toolRequest))),
                modelReply("已完成导出"), modelReply("下一轮"));

        var reply = chatService.sendMessage(new SendMessageCommand(user, id, "导出", List.of(input.getFileId())))
                .assistantMessage();
        assertEquals("已完成导出", reply.content());
        assertThat(reply.attachments()).extracting(file -> file.originalName())
                .containsExactly("报告-原稿.pdf", "摘要-原稿.pdf");
        assertThat(reply.attachments()).allMatch(file -> file.relationType() == FileRelationType.OUTPUT);
        assertEquals(reply.attachments(), messages.getHistoryForUser(user, id).getLast().attachments());
        assertTrue(chatService.sendMessage(request).assistantMessage().attachments().isEmpty());
    }

    @Test
    void generatedOutputCanBeReusedAsInputWhileKeepingBothLinks() {
        var request = newChatRequest("files-reuse");
        var id = request.conversationId();
        var user = request.userId();
        var upload = readyFile(user, "上传.pdf", FileSource.UPLOAD);
        var report = readyFile(user, "报告.pdf", FileSource.GENERATED);
        var question = messages.saveUserMessage(user, id, "生成报告");
        assertThrows(BusinessException.class, () -> messages.saveAssistantMessage(user, id, question.id(),
                "报告", null, null, List.of(), List.of(upload.getFileId())));
        messages.saveAssistantMessage(user, id, question.id(), "报告", null, null, List.of(), List.of(report.getFileId()));
        messages.saveUserMessage(user, id, "修改报告", List.of(report.getFileId()));

        var history = messages.getHistoryForUser(user, id);
        var output = history.get(1).attachments().getFirst();
        var input = history.get(2).attachments().getFirst();
        assertEquals(report.getFileId(), output.fileId());
        assertEquals(output.fileId(), input.fileId());
        assertEquals(FileRelationType.OUTPUT, output.relationType());
        assertEquals(FileRelationType.INPUT, input.relationType());
    }

    private StoredFile readyFile(String userId, String name, FileSource source) {
        var user = users.findById(userId).orElseThrow();
        var file = new StoredFile(user, name, UUID.randomUUID().toString(), FileType.PDF,
                "application/pdf", 100, source);
        file.markReady();
        return files.saveAndFlush(file);
    }

    @Test
    void deletedConversationCannotBeReadOrUsedForChat() throws Exception {
        var request = newChatRequest("read-deleted");
        var userId = request.userId();
        var conversationId = request.conversationId();
        var question = messages.saveUserMessage(userId, conversationId, request.content());
        var answer = messages.saveAssistantMessage(userId, conversationId, question.id(), "测试回复",
                null, null, List.of());
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        var history = get("/api/messages/history").session(sessionFor(userId))
                .param("conversationId", conversationId.toString());

        mvc.perform(history).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(deleteConversationRequest(conversationId, userId)).andExpect(status().isOk());
        mvc.perform(history).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(ResultCode.NOT_FOUND.code()));
        var historyError = assertThrows(BusinessException.class,
                () -> messages.getModelHistory(userId, conversationId, answer.sequence() + 1, 1));
        assertEquals(ResultCode.NOT_FOUND, historyError.getResultCode());
        var sendError = assertThrows(BusinessException.class, () -> chatService.sendMessage(request));
        assertEquals(ResultCode.NOT_FOUND, sendError.getResultCode());
        assertFalse(conversationTitles.needsTitle(conversationId, answer.sequence()));
        verify(model, never()).call(any(Prompt.class));
    }

    @Test
    void deleteRejectsBusyConversationAndSucceedsAfterReply() throws Exception {
        var request = newChatRequest("delete-busy");
        conversationTitles.renameTitleManually(request.conversationId(), request.userId(), "删除测试");
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        var modelStarted = new CountDownLatch(1);
        var finishModel = new CountDownLatch(1);
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            modelStarted.countDown();
            assertTrue(finishModel.await(10, TimeUnit.SECONDS));
            return modelReply();
        });

        try (var executor = Executors.newSingleThreadExecutor()) {
            var send = executor.submit(() -> chatService.sendMessage(request));
            try {
                assertTrue(modelStarted.await(10, TimeUnit.SECONDS));
                assertTrue(isBusy(request));
                mvc.perform(deleteConversationRequest(request.conversationId(), request.userId()))
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value(ResultCode.CONFLICT.code()));
                assertFalse(conversations.findById(request.conversationId()).orElseThrow().isDeleted());
            } finally {
                finishModel.countDown();
            }
            assertNotNull(send.get(10, TimeUnit.SECONDS).assistantMessage());
        }

        assertFalse(isBusy(request));
        mvc.perform(deleteConversationRequest(request.conversationId(), request.userId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.conversationId").value(request.conversationId()));
        assertTrue(conversations.findById(request.conversationId()).orElseThrow().isDeleted());
        mvc.perform(deleteConversationRequest(request.conversationId(), request.userId()))
                .andExpect(status().isOk());
    }

    @Test
    void concurrentSendIsRejectedWhileDatabaseBusyFlagIsSet() throws Exception {
        var request = newChatRequest("busy-success");
        var modelStarted = new CountDownLatch(1);
        var finishModel = new CountDownLatch(1);
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            modelStarted.countDown();
            assertTrue(finishModel.await(10, TimeUnit.SECONDS));
            return modelReply();
        });

        assertFalse(isBusy(request));
        try (var executor = Executors.newSingleThreadExecutor()) {
            var firstSend = executor.submit(() -> chatService.sendMessage(request));
            try {
                assertTrue(modelStarted.await(10, TimeUnit.SECONDS));
                assertTrue(isBusy(request));
                var conflict = assertThrows(BusinessException.class, () -> chatService.sendMessage(request));
                assertEquals(ResultCode.CONFLICT, conflict.getResultCode());
                assertTrue(isBusy(request));
            } finally {
                finishModel.countDown();
            }
            assertNotNull(firstSend.get(10, TimeUnit.SECONDS));
        }
        assertFalse(isBusy(request));
    }

    @Test
    void modelFailureReleasesDatabaseBusyFlagSoNextSendCanProceed() throws Exception {
        var request = newChatRequest("busy-failure");
        when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("model unavailable"))
                .thenReturn(modelReply(), modelReply("重试后的会话标题"));

        var failure = assertThrows(BusinessException.class, () -> chatService.sendMessage(request));
        assertEquals(ResultCode.AI_UNAVAILABLE, failure.getResultCode());
        assertFalse(isBusy(request));

        assertTrue(chatService.sendMessage(request).conversationTitlePending());
        assertFalse(isBusy(request));
        awaitTitleJobs();
        assertEquals("重试后的会话标题", conversations.findById(request.conversationId()).orElseThrow().getTitle());
    }

    @Test
    void firstReplyAndNextSendDoNotWaitForTheBackgroundTitle() throws Exception {
        var request = newChatRequest("first-title");
        var titleStarted = new CountDownLatch(1);
        var finishTitle = new CountDownLatch(1);
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            if (!isTitleRequest(invocation.getArgument(0))) return modelReply();
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            titleStarted.countDown();
            assertTrue(finishTitle.await(10, TimeUnit.SECONDS));
            return modelReply("  标题：“测试会话主题”\n多余说明");
        });

        try (var sender = Executors.newSingleThreadExecutor()) {
            try {
                var first = sender.submit(() -> chatService.sendMessage(request)).get(5, TimeUnit.SECONDS);
                assertEquals("测试回复", first.assistantMessage().content());
                assertNull(first.conversationTitle());
                assertTrue(first.conversationTitlePending());
                assertTrue(titleStarted.await(5, TimeUnit.SECONDS));
                assertFalse(isBusy(request));
                assertEquals(Conversation.DEFAULT_TITLE, conversations.findById(request.conversationId()).orElseThrow().getTitle());

                var nextRequest = new SendMessageCommand(request.userId(), request.conversationId(), "继续讨论");
                var next = sender.submit(() -> chatService.sendMessage(nextRequest)).get(5, TimeUnit.SECONDS);
                assertEquals("测试回复", next.assistantMessage().content());
                assertFalse(next.conversationTitlePending());
                assertFalse(isBusy(request));
            } finally {
                finishTitle.countDown();
            }
        }

        awaitTitleJobs();
        assertEquals("测试会话主题", conversations.findById(request.conversationId()).orElseThrow().getTitle());
        var prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(3)).call(prompts.capture());
        var requests = prompts.getAllValues();
        assertEquals(512, requests.getFirst().getOptions().getMaxTokens());
        assertEquals(512, requests.getLast().getOptions().getMaxTokens());
        var titleRequest = requests.get(1);
        var titleOptions = assertInstanceOf(OpenAiChatOptions.class, titleRequest.getOptions());
        assertThat(titleOptions.getToolCallbacks()).isNullOrEmpty();
        assertThat(titleOptions.getToolContext()).isNullOrEmpty();
        assertEquals(MODEL_OPTIONS.getModel(), titleOptions.getModel());
        assertEquals(MODEL_OPTIONS.getBaseUrl(), titleOptions.getBaseUrl());
        assertEquals(256, titleOptions.getMaxTokens());
        assertEquals(512, MODEL_OPTIONS.getMaxTokens());
        var titlePrompt = titleRequest.getInstructions();
        assertEquals(2, titlePrompt.size());
        assertTrue(titlePrompt.getFirst().getText().contains("第一轮问答"));
        assertTrue(titlePrompt.getLast().getText().contains("用户提问：\n测试问题"));
        assertTrue(titlePrompt.getLast().getText().contains("助手回复：\n测试回复"));
    }

    @Test
    void titleFailureDoesNotFailTheReplyOrGenerateATitleFromLaterTurns() throws Exception {
        var request = newChatRequest("title-failure");
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            if (isTitleRequest(invocation.getArgument(0))) {
                throw new IllegalStateException("title unavailable");
            }
            return modelReply();
        });

        var first = chatService.sendMessage(request);
        var next = chatService.sendMessage(request);

        assertEquals("测试回复", first.assistantMessage().content());
        assertTrue(first.conversationTitlePending());
        assertFalse(next.conversationTitlePending());
        assertFalse(isBusy(request));
        awaitTitleJobs();
        assertEquals(Conversation.DEFAULT_TITLE, conversations.findById(request.conversationId()).orElseThrow().getTitle());
        verify(model, times(3)).call(any(Prompt.class));
    }

    @Test
    void skipsTitleGenerationForAnAlreadyNamedConversation() {
        var request = newChatRequest("named-chat");
        var conversation = conversations.findById(request.conversationId()).orElseThrow();
        conversation.setTitle("已有标题");
        conversations.saveAndFlush(conversation);
        when(model.call(any(Prompt.class))).thenReturn(modelReply());

        assertFalse(chatService.sendMessage(request).conversationTitlePending());
        assertEquals("已有标题", conversations.findById(request.conversationId()).orElseThrow().getTitle());
        verify(model).call(any(Prompt.class));
    }

    @Test
    void backgroundTitleDoesNotOverwriteARenameDuringModelCall() throws Exception {
        var request = newChatRequest("rename-title");
        var titleStarted = new CountDownLatch(1);
        var finishTitle = new CountDownLatch(1);
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            if (!isTitleRequest(invocation.getArgument(0))) return modelReply();
            titleStarted.countDown();
            assertTrue(finishTitle.await(10, TimeUnit.SECONDS));
            return modelReply("自动标题");
        });

        try {
            assertTrue(chatService.sendMessage(request).conversationTitlePending());
            assertTrue(titleStarted.await(5, TimeUnit.SECONDS));
            var conversation = conversations.findById(request.conversationId()).orElseThrow();
            conversation.setTitle("手动修改的标题");
            conversations.saveAndFlush(conversation);
        } finally {
            finishTitle.countDown();
        }

        awaitTitleJobs();
        assertEquals("手动修改的标题", conversations.findById(request.conversationId()).orElseThrow().getTitle());
    }

    private static boolean isTitleRequest(Prompt prompt) {
        return prompt.getInstructions().getFirst().getText().contains("第一轮问答");
    }

    private SendMessageCommand newChatRequest(String userId) {
        var user = users.saveAndFlush(new User(userId, userId));
        var conversation = conversations.saveAndFlush(new Conversation(user));
        return new SendMessageCommand(userId, conversation.getId(), "测试问题");
    }

    private boolean isBusy(SendMessageCommand request) {
        return conversations.findById(request.conversationId()).orElseThrow().isBusy();
    }

    private static MockHttpServletRequestBuilder deleteConversationRequest(long conversationId, String userId) {
        return chatPost("/api/conversation/delete", userId).content("""
                {"conversationId":%d}
                """.formatted(conversationId));
    }

    private static MockHttpServletRequestBuilder chatPost(String path, String userId) {
        return post(path).session(sessionFor(userId)).header("X-Requested-With", "XMLHttpRequest")
                .contentType(MediaType.APPLICATION_JSON);
    }

    private static MockHttpSession sessionFor(String userId) {
        var session = new MockHttpSession();
        session.setAttribute(SESSION_USER_ID, userId);
        return session;
    }

    private ChatResponse modelReply() {
        return modelReply("测试回复");
    }

    private ChatResponse modelReply(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
