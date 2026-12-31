package com.inshot.hx.myhelper.chat.service;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 启动时读取聊天模板；插入的问题和参考资料只作为文本，不会被再次解析。 */
@Component
class ChatPrompts {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([^{}]*)}}");

    private final String system = load("system.txt", Set.of());
    private final String attachment = load("attachment.txt", Set.of());
    private final String currentQuestion = load("current-question.txt", Set.of("question", "knowledgeSection", "historySection"));
    private final String knowledgeReferences = load("knowledge-references.txt", Set.of("content"));
    private final String relatedHistory = load("related-history.txt", Set.of("content"));
    private final String titleSystem = load("title-system.txt", Set.of());
    private final String titleTurn = load("title-turn.txt", Set.of("question", "answer"));

    String system() {
        return system;
    }

    String attachment() {
        return attachment;
    }

    String titleSystem() {
        return titleSystem;
    }

    String titleTurn(String question, String answer) {
        return render(titleTurn, Map.of("question", question, "answer", answer));
    }

    String currentQuestion(String question, String knowledge, String history) {
        String knowledgeSection = knowledge.isBlank() ? "" : render(knowledgeReferences, Map.of("content", knowledge));
        String historySection = history.isBlank() ? "" : render(relatedHistory, Map.of("content", history));
        return render(currentQuestion, Map.of("question", question, "knowledgeSection", knowledgeSection,
                "historySection", historySection));
    }

    private static String load(String file, Set<String> required) {
        String path = "prompts/chat/" + file;
        try {
            String template = new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");
            var placeholders = PLACEHOLDER.matcher(template).results().map(match -> match.group(1)).toList();
            if (template.isBlank() || placeholders.size() != required.size() || !required.equals(Set.copyOf(placeholders))) {
                throw new IllegalStateException("聊天提示词为空或占位符不匹配：" + path + "，预期占位符：" + required);
            }
            return template;
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取聊天提示词：" + path, exception);
        }
    }

    private static String render(String template, Map<String, String> values) {
        return PLACEHOLDER.matcher(template).replaceAll(match -> Matcher.quoteReplacement(values.get(match.group(1))));
    }
}
