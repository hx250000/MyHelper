package com.inshot.hx.myhelper.chat.service;

import com.google.genai.errors.ApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Google SDK 将错误说明和 Details 合并在 message() 中，不能直接记录整个异常。 */
@Slf4j
final class GoogleGenAiFailure {

    private static final Pattern ERROR_REASON = Pattern.compile("\"reason\"\\s*:\\s*\"([A-Z][A-Z0-9_]{1,62})\"");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)https?://\\S+|AIza[\\w-]+|AQ\\.[\\w.-]+|Bearer\\s+\\S+"
                    + "|(?:x-goog-api-key|api[_ -]?key|key|token|authorization)[\"']?\\s*[:=]\\s*.*");

    private GoogleGenAiFailure() {
    }

    static String reason(ApiException error) {
        String message = error.message();
        if (message != null && message.startsWith("Thinking level is unsupported:")) {
            return "unsupported_thinking_level";
        }
        int details = message == null ? -1 : message.indexOf("Details: ");
        if (details >= 0) {
            var match = ERROR_REASON.matcher(message).region(details, message.length());
            if (match.find()) return match.group(1);
        }
        // HTTP/2 的 status() 可能为空，HTTP/1.1 则可能只是 "Bad Request"。
        String status = error.status();
        if (status != null && status.matches("[A-Z][A-Z0-9_]{1,62}")) return status;
        if (message == null || message.isBlank()) return "google_empty_error";
        return "google_api_error";
    }

    static void logDetails(ApiException error, Prompt prompt, String operation, Long conversationId) {
        if (!log.isDebugEnabled()) return;
        String frames = Arrays.stream(error.getStackTrace())
                .map(frame -> "\n\tat " + frame)
                .collect(Collectors.joining());
        log.debug("ai_model_exception operation={} conversationId={} {}: {} {}{}", operation, conversationId,
                error.getClass().getName(), error.code(), summary(error.message(), prompt), frames);
    }

    private static String summary(String message, Prompt prompt) {
        if (message == null || message.isBlank()) return "[no message]";
        String line = message.lines().findFirst().orElse("").strip();
        if (line.startsWith("Details:")) return "[details omitted]";
        for (var instruction : prompt.getInstructions()) {
            String text = instruction.getText();
            if (text == null) continue;
            if (text.lines().map(String::strip).anyMatch(part -> echoes(line, part))) {
                return "[prompt omitted]";
            }
        }
        String clean = SECRET.matcher(line).replaceAll("[redacted]").replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", " ");
        return clean.length() <= 512 ? clean : clean.substring(0, 512) + "…";
    }

    private static boolean echoes(String line, String part) {
        if (part.isEmpty() || !line.contains(part)) return false;
        // 避免测试问题 "hi" 误匹配 "thinkingLevel"。
        return part.length() > 3 || Pattern.compile("(?<![a-zA-Z])" + Pattern.quote(part) + "(?![a-zA-Z])")
                .matcher(line).find();
    }
}
