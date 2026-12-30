package com.inshot.hx.myhelper.chat.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.google.genai.errors.ClientException;
import com.google.genai.errors.ServerException;
import com.inshot.hx.myhelper.chat.service.dto.ChatContext;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.tools.ChatToolContext;
import com.inshot.hx.myhelper.tools.TimeTools;
import com.openai.core.http.Headers;
import com.openai.errors.InternalServerException;
import com.openai.errors.OpenAIIoException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class AiServiceLoggingTest {

    private static final String PRIVATE_QUESTION = "private-question-not-for-logs";
    private static final String PRIVATE_ERROR = "private-upstream-details-not-for-logs";

    private final Logger googleLogger = (Logger) LoggerFactory.getLogger(GoogleGenAiFailure.class);
    private final Level originalLevel = googleLogger.getLevel();
    private final ChatModel model = mock(ChatModel.class);
    private AiService service;

    @BeforeEach
    void configureModel() {
        // 其他 Spring 测试可能已从开发者的 .env 加载 DEBUG，显式隔离两种日志级别。
        googleLogger.setLevel(Level.INFO);
        when(model.getOptions()).thenReturn(OpenAiChatOptions.builder().model("test-model").build());
        service = new AiService(model, new ChatContextBudget(8192), new ChatPrompts(), new TimeTools(), List.of());
    }

    @AfterEach
    void restoreLogLevel() {
        googleLogger.setLevel(originalLevel);
    }

    @Test
    void logsUpstreamStatusFromWrappedSdkExceptionWithoutLoggingItsMessage(CapturedOutput output) {
        var failure = new IllegalStateException(PRIVATE_ERROR, sdkUnavailable());
        when(model.call(any(Prompt.class))).thenThrow(failure);

        var error = assertThrows(BusinessException.class,
                () -> service.chat(PRIVATE_QUESTION, new ChatContext(List.of(), List.of(), List.of()),
                        new ChatToolContext("user-a", 75L, List.of())));

        assertEquals(ResultCode.AI_UNAVAILABLE, error.getResultCode());
        assertThat(output.getAll())
                .contains("ai_model_failure operation=chat conversationId=75 model=test-model errorType=upstream_5xx httpStatus=503")
                .containsPattern("durationMs=\\d+ exceptionType=java\\.lang\\.IllegalStateException")
                .contains("rootCauseType=com.openai.errors.InternalServerException")
                .doesNotContain(PRIVATE_ERROR, PRIVATE_QUESTION);
    }

    @Test
    void logsWrappedGoogleServerFailureForTitleWithoutFailingChat(CapturedOutput output) {
        when(model.call(any(Prompt.class))).thenThrow(new RuntimeException(PRIVATE_ERROR,
                new ServerException(503, PRIVATE_ERROR, PRIVATE_ERROR)));

        assertNull(service.generateConversationTitle(75L, PRIVATE_QUESTION, "answer"));

        assertThat(output.getAll())
                .contains("operation=title conversationId=75 model=test-model errorType=upstream_5xx httpStatus=503")
                .contains("rootCauseType=com.google.genai.errors.ServerException")
                .doesNotContain(PRIVATE_ERROR, PRIVATE_QUESTION);
    }

    @ParameterizedTest
    @CsvSource({"400,upstream_4xx", "403,upstream_4xx", "404,upstream_4xx", "429,rate_limited"})
    void logsWrappedGoogleClientStatusWithoutPrivateDetails(int status, String type, CapturedOutput output) {
        when(model.call(any(Prompt.class))).thenThrow(new RuntimeException(PRIVATE_ERROR,
                new ClientException(status, PRIVATE_ERROR, PRIVATE_ERROR)));

        var error = assertThrows(BusinessException.class, () -> service.chatWithoutHistory(PRIVATE_QUESTION));

        assertEquals(ResultCode.AI_UNAVAILABLE, error.getResultCode());
        assertThat(output.getAll())
                .contains("operation=chat conversationId=null model=test-model errorType=" + type + " httpStatus=" + status)
                .contains("exceptionType=java.lang.RuntimeException rootCauseType=com.google.genai.errors.ClientException")
                .doesNotContain(PRIVATE_ERROR, PRIVATE_QUESTION);
    }

    @Test
    void logsGoogleReasonWithoutTheErrorBodyByDefault(CapturedOutput output) {
        String message = "API key not valid.\nDetails: {\"reason\":\"API_KEY_INVALID\",\"metadata\":\""
                + PRIVATE_ERROR + "\"}";
        when(model.call(any(Prompt.class))).thenThrow(new RuntimeException(PRIVATE_ERROR,
                new ClientException(400, "Bad Request", message)));

        var error = assertThrows(BusinessException.class, () -> service.chatWithoutHistory(PRIVATE_QUESTION));

        assertThat(output.getAll()).contains("reason=API_KEY_INVALID")
                .doesNotContain("ai_model_exception", "API key not valid.", PRIVATE_ERROR, PRIVATE_QUESTION);
        assertThat(error.getMessage()).isEqualTo("大模型暂不可用");
    }

    @Test
    void identifiesUnsupportedThinkingLevelWithoutDebugLogging(CapturedOutput output) {
        String message = "Thinking level is unsupported: THINKING_LEVEL_MINIMAL";
        when(model.call(any(Prompt.class))).thenThrow(new RuntimeException(PRIVATE_ERROR,
                new ClientException(400, "", message)));

        assertThrows(BusinessException.class, () -> service.chatWithoutHistory(PRIVATE_QUESTION));

        assertThat(output.getAll()).contains("httpStatus=400", "reason=unsupported_thinking_level")
                .doesNotContain(message, PRIVATE_QUESTION, PRIVATE_ERROR);
    }

    @Test
    void debugShowsGoogleMessageAndFramesWithoutCredentialsDetailsOrPrompt(CapturedOutput output) {
        googleLogger.setLevel(Level.DEBUG);
        var invalid = new ClientException(400, "INVALID_ARGUMENT",
                "Unsupported thinkingLevel. x-goog-api-key: secret-value\r\nDetails: " + PRIVATE_ERROR);
        var echoed = new ClientException(400, "", "Invalid input: " + PRIVATE_QUESTION);
        var detailsOnly = new ClientException(400, "", "Details: " + PRIVATE_ERROR);
        when(model.call(any(Prompt.class))).thenThrow(new RuntimeException(PRIVATE_ERROR, invalid))
                .thenThrow(echoed, detailsOnly);

        assertThrows(BusinessException.class, () -> service.chatWithoutHistory("hi"));
        assertThrows(BusinessException.class, () -> service.chatWithoutHistory(PRIVATE_QUESTION));
        assertThrows(BusinessException.class, () -> service.chatWithoutHistory(PRIVATE_QUESTION));

        assertThat(output.getAll()).contains("reason=INVALID_ARGUMENT", "ai_model_exception operation=chat",
                        "com.google.genai.errors.ClientException: 400 Unsupported thinkingLevel. [redacted]",
                        "at " + getClass().getName(), "[prompt omitted]", "[details omitted]")
                .doesNotContain("secret-value", "Details:", PRIVATE_ERROR, PRIVATE_QUESTION);
    }

    @Test
    void logsTimeoutFromSdkIoCauseWithoutAnHttpStatus(CapturedOutput output) {
        when(model.call(any(Prompt.class))).thenThrow(new OpenAIIoException(PRIVATE_ERROR,
                new SocketTimeoutException(PRIVATE_ERROR)));

        assertThrows(BusinessException.class, () -> service.chatWithoutHistory(PRIVATE_QUESTION));

        assertThat(output.getAll())
                .contains("ai_model_failure operation=chat conversationId=null model=test-model errorType=timeout httpStatus=null")
                .contains("rootCauseType=java.net.SocketTimeoutException")
                .doesNotContain(PRIVATE_ERROR, PRIVATE_QUESTION);
    }

    @Test
    void logsRateLimitFromSpringHttpExceptions(CapturedOutput output) {
        when(model.call(any(Prompt.class))).thenThrow(new RestClientResponseException(
                PRIVATE_ERROR, 429, "Too Many Requests", null, null, null));

        assertThrows(BusinessException.class, () -> service.chatWithoutHistory(PRIVATE_QUESTION));

        assertThat(output.getAll()).contains("errorType=rate_limited httpStatus=429")
                .doesNotContain(PRIVATE_ERROR, PRIVATE_QUESTION);
    }

    @Test
    void logsWhyAResponseWithNoUsableTextWasRejected(CapturedOutput output) {
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("  ")))));

        assertThrows(BusinessException.class, () -> service.chatWithoutHistory(PRIVATE_QUESTION));

        assertThat(output.getAll()).contains("errorType=invalid_response httpStatus=null", "reason=blank_text")
                .doesNotContain(PRIVATE_QUESTION);
    }

    @Test
    void logsTitleGenerationDurationWithoutLoggingTheTitle(CapturedOutput output) {
        String privateTitle = "private-title-not-for-logs";
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage(privateTitle)))));

        assertEquals(privateTitle, service.generateConversationTitle(75L, PRIVATE_QUESTION, "private-answer-not-for-logs"));

        assertThat(output.getAll())
                .containsPattern("title_generation status=success conversationId=75 model=test-model durationMs=\\d+")
                .doesNotContain(PRIVATE_QUESTION, "private-answer-not-for-logs", privateTitle);
    }

    @Test
    void titleFailureIdentifiesTheOperationAndRemainsNonFatal(CapturedOutput output) {
        when(model.call(any(Prompt.class))).thenThrow(sdkUnavailable());

        assertNull(service.generateConversationTitle(75L, PRIVATE_QUESTION, "private-answer-not-for-logs"));

        assertThat(output.getAll())
                .contains("ai_model_failure operation=title conversationId=75 model=test-model errorType=upstream_5xx httpStatus=503")
                .containsPattern("durationMs=\\d+")
                .contains("finishReason=null completionTokens=null")
                .doesNotContain(PRIVATE_QUESTION, "private-answer-not-for-logs");
    }

    @Test
    void logsDurationWhenAResponseNormalizesToAnEmptyTitle(CapturedOutput output) {
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("标题：『』")))));

        assertNull(service.generateConversationTitle(79L, PRIVATE_QUESTION, "private-answer-not-for-logs"));

        assertThat(output.getAll())
                .contains("ai_model_failure operation=title conversationId=79 model=test-model errorType=invalid_response")
                .containsPattern("durationMs=\\d+")
                .contains("reason=blank_title");
    }

    @Test
    void logsFinishReasonAndCompletionTokensForAnEmptyTitle(CapturedOutput output) {
        var generation = new Generation(new AssistantMessage("  "),
                ChatGenerationMetadata.builder().finishReason("LENGTH").build());
        var metadata = ChatResponseMetadata.builder().usage(new DefaultUsage(200, 256, 456)).build();
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(generation), metadata));

        assertNull(service.generateConversationTitle(79L, PRIVATE_QUESTION, "private-answer-not-for-logs"));

        assertThat(output.getAll())
                .contains("ai_model_failure operation=title conversationId=79 model=test-model errorType=invalid_response")
                .contains("reason=blank_text finishReason=LENGTH completionTokens=256")
                .doesNotContain(PRIVATE_QUESTION, "private-answer-not-for-logs");
    }

    private static InternalServerException sdkUnavailable() {
        return InternalServerException.builder().statusCode(503).headers(Headers.builder().build()).build();
    }
}
