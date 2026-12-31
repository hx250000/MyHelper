package com.inshot.hx.myhelper.chat.service;

import com.google.genai.errors.ApiException;
import com.inshot.hx.myhelper.chat.api.dto.AiResponse;
import com.inshot.hx.myhelper.chat.api.dto.ChatResult;
import com.inshot.hx.myhelper.chat.api.dto.KnowledgeReference;
import com.inshot.hx.myhelper.chat.api.dto.MessageResponse;
import com.inshot.hx.myhelper.chat.service.dto.ChatContext;
import com.inshot.hx.myhelper.chat.service.dto.HistorySelection;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.entity.KnowledgeMetadata;
import com.inshot.hx.myhelper.file.api.dto.FileResource;
import com.inshot.hx.myhelper.service.MarkdownChunker;
import com.inshot.hx.myhelper.tools.ChatToolContext;
import com.inshot.hx.myhelper.tools.FileGenerationTool;
import com.inshot.hx.myhelper.tools.TimeTools;
import com.openai.errors.OpenAIInvalidDataException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

@Slf4j
@Service
public class AiService {

    private static final int MAX_KNOWLEDGE_TOKENS = 1024;
    private static final int MAX_HISTORY_REFERENCE_TOKENS = 1024;
    private static final int MAX_TITLE_LENGTH = 40;
    private static final int MAX_TITLE_INPUT_LENGTH = 1024;
    private static final int MAX_TITLE_OUTPUT_TOKENS = 256;

    private final ChatClient chatClient;
    private final String modelName;
    private final ChatContextBudget contextBudget;
    private final ChatPrompts chatPrompts;
    private final TimeTools timeTools;
    private final List<FileGenerationTool> fileTools;
    private final int systemPromptTokens;

    AiService(ChatModel chatModel, ChatContextBudget contextBudget, ChatPrompts chatPrompts, TimeTools timeTools,
              List<FileGenerationTool> fileTools) {
        // 参考资料已由 ChatContextService 检索，避免使用带检索 Advisor 的 ragChatClient。
        this.chatClient = ChatClient.create(chatModel);
        var options = chatModel.getOptions();
        this.modelName = options.getModel();
        this.contextBudget = contextBudget;
        this.chatPrompts = chatPrompts;
        this.timeTools = timeTools;
        this.fileTools = List.copyOf(fileTools);
        this.systemPromptTokens = contextBudget.estimateMessage(chatPrompts.system());
        log.info("Tools available: {}, {}", this.timeTools, this.fileTools);
    }

    public AiResponse chatWithoutHistory(String message) {
        return chat(List.of(), message);
    }

    /** 标题是独立的轻量请求，不混入历史轮次或检索资料。 */
    String generateConversationTitle(Long conversationId, String question, String answer) {
        String system = chatPrompts.titleSystem();
        String turn = chatPrompts.titleTurn(limitCodePoints(question, MAX_TITLE_INPUT_LENGTH),
                limitCodePoints(answer, MAX_TITLE_INPUT_LENGTH));
        if (contextBudget.remainAfter(contextBudget.estimateMessage(system)) < contextBudget.estimateMessage(turn)) {
            return null;
        }
        // ChatClient 将本次请求的输出上限合并到供应商默认选项，不影响正文。
        var titleOptions = ChatOptions.builder().maxTokens(MAX_TITLE_OUTPUT_TOKENS).build();
        var prompt = new Prompt(List.of(new SystemMessage(system), new UserMessage(turn)), titleOptions);
        long startedAt = System.nanoTime();
        ChatResponse response;
        try {
            response = invokeModel("title", conversationId, prompt, startedAt, null);
        } catch (RuntimeException exception) {
            // invokeModel 已记录上游错误；标题不可用不影响正文。
            return null;
        }
        String invalidReason = invalidResponseReason(response);
        if (invalidReason != null) {
            logModelFailure("title", conversationId, prompt, startedAt, null, invalidReason, response);
            return null;
        }

        String title = response.getResult().getOutput().getText().lines()
                .map(String::strip).filter(line -> !line.isEmpty()).findFirst().orElse("")
                .replaceFirst("^(?:#{1,6}\\s+)?(?:标题[:：]\\s*)?", "")
                .replaceAll("^[\\s\"'“‘「『`*]+|[\\s\"'”’」』`*]+$", "");
        if (title.isBlank()) {
            logModelFailure("title", conversationId, prompt, startedAt, null, "blank_title", response);
            return null;
        }
        log.info("title_generation status=success conversationId={} model={} durationMs={}",
                conversationId, modelName, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
        return limitCodePoints(title, MAX_TITLE_LENGTH).stripTrailing();
    }

    private static String limitCodePoints(String text, int maxLength) {
        return text.codePointCount(0, text.length()) <= maxLength ? text
                : text.substring(0, text.offsetByCodePoints(0, maxLength));
    }

    public AiResponse chat(List<MessageResponse> history, String message) {
        return chat(history, message, List.of()).response();
    }

    /** 发送当前问题、预算内的参考资料和最近的完整问答。 */
    public ChatResult chat(List<MessageResponse> history, String message, List<Document> knowledge) {
        return chat(history, message, List.of(), knowledge, List.of());
    }

    /** 发送当前问题、预算内的参考资料和最近的完整问答。 */
    // history为保留的最近几轮对话，historyReferences 是语义检索出的较早对话，knowledge 是知识库检索出的参考资料
    public ChatResult chat(List<MessageResponse> history, String message, List<FileResource> files, List<Document> knowledge,
                           List<Document> historyReferences) {
        var context = new ChatContext(history, knowledge, historyReferences);
        return chat(message, context, files == null ? List.of() : List.copyOf(files), null);
    }

    ChatResult chat(String message, ChatContext context, ChatToolContext tools) {
        return chat(message, context, tools.attachments(), tools);
    }

    private ChatResult chat(String message, ChatContext context, List<FileResource> attachments, ChatToolContext tools) {
        var history = context.dialogueHistory();
        var knowledge = context.knowledge();
        var historyReferences = context.historyReferences();
        String question = buildAttachmentPrompt(message, attachments);
        int questionTokens = validateQuestion(message, question);
        CurrentMessage current = buildCurrentMessage(question, questionTokens, knowledge, historyReferences);
        HistorySelection selectedHistory = contextBudget.fitHistory(
                toModelHistory(history), current.tokens() + systemPromptTokens);
        List<Message> messages = new ArrayList<>(selectedHistory.messages().size() + 2);
        messages.add(new SystemMessage(chatPrompts.system()));
        // 近期完整问答，保留原始 user/assistant 角色并按时间从旧到新排列，仅作上下文。
        messages.addAll(selectedHistory.messages());
        UserMessage userMessage = UserMessage.builder()
                .text(current.text())
                .media(buildMedia(attachments))
                .build();
        messages.add(userMessage);
        var estimates = new PromptEstimates(systemPromptTokens, questionTokens,
                selectedHistory.estimatedTokens() + current.historyTokens(),
                Math.max(0, current.tokens() - questionTokens - current.historyTokens()),
                history.size(), selectedHistory.messages().size(), historyReferences.size(),
                current.includedHistory(), knowledge.size(), current.includedChunks());
        var response = callModel(new Prompt(messages), estimates, tools);
        return tools == null ? new ChatResult(response, current.references())
                : new ChatResult(response, current.references(), tools.generatedFileIds());
    }

    private AiResponse callModel(Prompt prompt, PromptEstimates estimates, ChatToolContext tools) {
        Long conversationId = tools == null ? null : tools.conversationId();
        long startedAt = System.nanoTime();
        ChatResponse response;
        try {
            response = invokeModel("chat", conversationId, prompt, startedAt, tools);
        } catch (RuntimeException exception) {
            logTokenUsage("upstream_error", null, estimates, startedAt);
            throw new BusinessException(ResultCode.AI_UNAVAILABLE,
                    "大模型暂不可用");
        }

        String invalidReason = invalidResponseReason(response);
        if (invalidReason != null) {
            logTokenUsage("invalid_response", response, estimates, startedAt);
            logModelFailure("chat", conversationId, prompt, startedAt, null, invalidReason, response);
            throw new BusinessException(ResultCode.AI_UNAVAILABLE, "大模型未返回文本，请重试");
        }
        // 保留模型、结束原因和用量，统一转成业务 DTO。
        logTokenUsage("success", response, estimates, startedAt);
        return AiResponse.from(response);
    }

    private List<Media> buildMedia(
            List<FileResource> files
    ) {
        List<Media> media = new ArrayList<>();

        for (FileResource file : files) {

            MimeType mimeType =
                    MimeTypeUtils.parseMimeType(file.mimeType());

            MimeType aiMimeType =
                    resolveAiMimeType(mimeType);

            media.add(new Media(
                    aiMimeType,
                    file.resource()
            ));
        }

        return media;
    }

    private String buildAttachmentPrompt(
            String question,
            List<FileResource> files
    ) {
        if (files == null || files.isEmpty()) {
            return question;
        }

        StringBuilder builder = new StringBuilder();

        builder.append(chatPrompts.attachment().stripTrailing()).append("\n");

        for (int i = 0; i < files.size(); i++) {
            builder.append(i + 1)
                    .append("、")
                    .append(files.get(i).originalName()
                            .replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", " ")
                            .replace('<', '＜').replace('>', '＞'))
                    .append("\n");
        }

        builder.append("\n以下是当前问题：\n")
                .append(question);

        return builder.toString();
    }

    private ChatResponse invokeModel(String operation, Long conversationId, Prompt prompt, long startedAt,
                                     ChatToolContext tools) {
        log.info("prompt:{}",prompt);
        try {
            var request = chatClient.prompt(prompt);
            if ("chat".equals(operation)) {
                request.tools(timeTools);
                if (tools != null && !fileTools.isEmpty()) {
                    request
                            .tools(fileTools.toArray())
                            .toolContext(tools.asMap());
                }
            }
            return request.call().chatResponse();
        } catch (RuntimeException exception) {
            logModelFailure(operation, conversationId, prompt, startedAt, exception, null, null);
            throw exception;
        }
    }

    /**
     * 将上传文件的 MIME 类型转换为 AI 支持的 MIME 类型
     */
    public MimeType resolveAiMimeType(MimeType mimeType) {
        return switch (mimeType.toString()) {
            case "application/json",
                 "application/xml",
                 "text/xml",
                 "text/html",
                 "text/csv",
                 "text/markdown" -> MimeTypeUtils.TEXT_PLAIN;

            default -> mimeType;
        };
    }

    private void logModelFailure(String operation, Long conversationId, Prompt prompt, long startedAt,
                                 RuntimeException exception, String reason, ChatResponse response) {
        var failure = ModelFailure.from(exception);
        var generation = response == null ? null : response.getResult();
        var generationMetadata = generation == null ? null : generation.getMetadata();
        String finishReason = generationMetadata == null ? null : generationMetadata.getFinishReason();
        var usage = AiResponse.TokenUsage.from(response == null ? null : response.getMetadata());
        // 常规日志只记录诊断字段，Google SDK 的详细信息由独立的调试日志处理。
        if (failure.googleError() != null) {
            reason = GoogleGenAiFailure.reason(failure.googleError());
        }
        log.warn("ai_model_failure operation={} conversationId={} model={} errorType={} httpStatus={} "
                        + "durationMs={} exceptionType={} rootCauseType={} reason={} "
                        + "finishReason={} completionTokens={}",
                operation, conversationId, modelName, failure.errorType(),
                failure.httpStatus(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt),
                exception == null ? null : exception.getClass().getName(), failure.rootCauseType(), reason,
                finishReason == null || finishReason.isBlank() ? null : finishReason,
                usage == null ? null : usage.completionTokens());
        if (failure.googleError() != null) {
            GoogleGenAiFailure.logDetails(failure.googleError(), prompt, operation, conversationId);
        }
    }

    private static String invalidResponseReason(ChatResponse response) {
        if (response == null) return "missing_response";
        var result = response.getResult();
        if (result == null) return "missing_generation";
        String text = result.getOutput().getText();
        if (text == null) return "missing_text";
        return text.isBlank() ? "blank_text" : null;
    }

    private record ModelFailure(String errorType, Integer httpStatus, String rootCauseType, ApiException googleError) {
        private static ModelFailure from(RuntimeException exception) {
            Integer status = null;
            ApiException googleError = null;
            Throwable root = null;
            boolean timeout = false;
            boolean network = false;
            boolean invalidResponse = exception == null;
            // SDK 异常可能被 Spring 或业务层包装；限制遍历深度以防异常原因形成环。
            Throwable cause = exception;
            for (int depth = 0; cause != null && cause != root && depth < 16; depth++, cause = cause.getCause()) {
                root = cause;
                if (status == null && cause instanceof OpenAIServiceException sdkError) {
                    status = sdkError.statusCode();
                } else if (status == null && cause instanceof ApiException genAiError) {
                    status = genAiError.code();
                    googleError = genAiError;
                } else if (status == null && cause instanceof RestClientResponseException restError) {
                    status = restError.getStatusCode().value();
                }
                // OkHttp 的整次调用超时也可能是 InterruptedIOException("timeout")。
                timeout |= cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException
                        || cause instanceof TimeoutException
                        || (cause instanceof InterruptedIOException && "timeout".equals(cause.getMessage()));
                network |= cause instanceof OpenAIIoException || cause instanceof IOException;
                invalidResponse |= cause instanceof OpenAIInvalidDataException;
            }
            String type = status != null ? httpErrorType(status)
                    : timeout ? "timeout"
                    : invalidResponse ? "invalid_response"
                    : network ? "network_error" : "unexpected_error";
            return new ModelFailure(type, status, root == null ? null : root.getClass().getName(), googleError);
        }

        private static String httpErrorType(int status) {
            if (status == 429) return "rate_limited";
            if (status >= 500 && status < 600) return "upstream_5xx";
            if (status >= 400 && status < 500) return "upstream_4xx";
            return "upstream_http_error";
        }
    }

    private List<Message> toModelHistory(List<MessageResponse> history) {
        List<Message> historyMessages = new ArrayList<>(history.size());
        for (var item : history) {
            Message historyMessage = switch (item.role()) {
                case "user" -> new UserMessage(item.content());
                case "assistant" -> new AssistantMessage(item.content());
                default -> {
                    log.error("构建模型上下文失败：历史消息角色不是 user 或 assistant，messageId={}, conversationId={}, role={}",
                            item.id(), item.conversationId(), item.role());
                    throw new IllegalArgumentException("不支持的历史消息角色：" + item.role());
                }
            };
            historyMessages.add(historyMessage);
        }
        return historyMessages;
    }

    private CurrentMessage buildCurrentMessage(String question, int questionTokens, List<Document> knowledge,
                                               List<Document> historyReferences) {
        var historySection = fitPromptSection(historyReferences, question, questionTokens, MAX_HISTORY_REFERENCE_TOKENS,
                Document::getText, text -> chatPrompts.currentQuestion(question, "", text));
        var knowledgeSection = fitPromptSection(knowledge, historySection.prompt(), historySection.tokens(),
                MAX_KNOWLEDGE_TOKENS, AiService::formatKnowledgeSnippet,
                text -> chatPrompts.currentQuestion(question, text, historySection.sectionText()));

        var references = knowledgeSection.included().stream()
                .map(AiService::toKnowledgeReference)
                .filter(Objects::nonNull)
                .toList();
        return new CurrentMessage(knowledgeSection.prompt(), knowledgeSection.tokens(),
                historySection.tokens() - questionTokens, historySection.included().size(),
                knowledgeSection.included().size(), references);
    }

    /** 用本段加入前的 Prompt 作为固定基线，限制这一整段的累计增量。 */
    private PromptSection fitPromptSection(List<Document> documents, String basePrompt, int baseTokens,
                                           int sectionLimit, Function<Document, String> formatSnippet,
                                           Function<String, String> renderPrompt) {
        int maxAddedTokens = Math.min(sectionLimit,
                contextBudget.remainAfter(baseTokens + systemPromptTokens));
        String sectionText = "";
        String prompt = basePrompt;
        int tokens = baseTokens;
        List<Document> included = new ArrayList<>();
        for (Document document : documents) {
            String text = document.getText();
            if (text == null || text.isBlank()) continue;

            String snippet = formatSnippet.apply(document);
            String candidateSection = sectionText.isEmpty() ? snippet : sectionText + "\n---\n" + snippet;
            String candidate = renderPrompt.apply(candidateSection);
            int candidateTokens = contextBudget.estimateMessage(candidate);
            if (candidateTokens - baseTokens > maxAddedTokens) continue;

            sectionText = candidateSection;
            prompt = candidate;
            tokens = candidateTokens;
            included.add(document);
        }
        return new PromptSection(sectionText, prompt, tokens, included);
    }

    private static String formatKnowledgeSnippet(Document document) {
        String source = knowledgeSource(document);
        return source == null ? document.getText() : "来源：" + source + "\n" + document.getText();
    }

    private static KnowledgeReference toKnowledgeReference(Document document) {
        String source = knowledgeSource(document);
        if (source == null) return null;

        return new KnowledgeReference(source, MarkdownChunker.sectionTitle(document.getText()));
    }

    private static String knowledgeSource(Document document) {
        Object sourceMetadata = document.getMetadata().get(KnowledgeMetadata.SOURCE);
        return sourceMetadata instanceof String name && !name.isBlank() ? name : null;
    }

    int validateQuestion(String message) {
        return validateQuestion(message, message);
    }

    // 原始输入受字符数限制，模型文本预算还需包含附件清单。
    private int validateQuestion(String message, String promptText) {
        if (message == null || message.isBlank()) {
            log.warn("调用大模型前校验失败：消息为 null 或空白");
            throw new BusinessException(ResultCode.BAD_REQUEST, "消息不能为空");
        }
        if (message.length() > 10000) {
            log.warn("调用大模型前校验失败：消息超过 10000 个字符，messageLength={}", message.length());
            throw new BusinessException(ResultCode.BAD_REQUEST, "消息不能超过 10000 个字符");
        }
        int questionTokens = contextBudget.requireQuestionFits(promptText);
        if (contextBudget.remainAfter(questionTokens) < systemPromptTokens) {
            log.warn("调用大模型前校验失败：问题与系统提示词合计超过输入预算，messageLength={}",
                    message.length());
            throw new BusinessException(ResultCode.BAD_REQUEST, "本次问题超出模型输入预算，请缩短后重试");
        }
        return questionTokens;
    }

    private void logTokenUsage(String status, ChatResponse response, PromptEstimates estimates, long startedAt) {
        if (!log.isInfoEnabled()) return;

        var metadata = response == null ? null : response.getMetadata();
        var usage = AiResponse.TokenUsage.from(metadata);
        if (usage != null) {
            contextBudget.observePromptUsage(estimates.estimatedInputTokens(), usage.promptTokens());
        }

        log.info("chat_token_usage status={} model={} durationMs={} promptTokens={} completionTokens={} totalTokens={} "
                        + "estimatedInputTokens={} estimatedSystemTokens={} estimatedQuestionTokens={} "
                        + "estimatedHistoryTokens={} estimatedKnowledgeTokens={} "
                        + "candidateHistoryMessages={} selectedHistoryMessages={} retrievedHistoryTurns={} includedHistoryTurns={} "
                        + "retrievedChunks={} includedChunks={}",
                status, metadata == null || metadata.getModel() == null || metadata.getModel().isBlank()
                        ? null : metadata.getModel(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt),
                usage == null ? null : usage.promptTokens(), usage == null ? null : usage.completionTokens(),
                usage == null ? null : usage.totalTokens(),
                estimates.estimatedInputTokens(),
                estimates.systemTokens(), estimates.questionTokens(),
                estimates.historyTokens(), estimates.knowledgeTokens(),
                estimates.candidateHistoryMessages(), estimates.selectedHistoryMessages(),
                estimates.retrievedHistoryTurns(), estimates.includedHistoryTurns(),
                estimates.retrievedChunks(), estimates.includedChunks());
    }

    private record PromptSection(String sectionText, String prompt, int tokens, List<Document> included) {
    }

    private record CurrentMessage(String text, int tokens, int historyTokens, int includedHistory,
                                  int includedChunks, List<KnowledgeReference> references) {
    }

    private record PromptEstimates(int systemTokens, int questionTokens, int historyTokens, int knowledgeTokens,
                                   int candidateHistoryMessages, int selectedHistoryMessages,
                                   int retrievedHistoryTurns, int includedHistoryTurns,
                                   int retrievedChunks, int includedChunks) {
        private int estimatedInputTokens() {
            return systemTokens + questionTokens + historyTokens + knowledgeTokens;
        }
    }
}
