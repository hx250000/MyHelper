package com.inshot.hx.myhelper.service;

import org.jspecify.annotations.NonNull;
import org.springframework.ai.document.Document;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.transformer.splitter.TextSplitter;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 按 Markdown 一级至六级标题切片，保留前言，并在每片正文前补齐所属标题。 */
public final class MarkdownChunker extends TextSplitter {
    // 与 Spring AI 默认分批策略使用相同的估算器，并为聊天的 1024 token 知识预算留出来源和提示词空间。
    private static final int MAX_CHUNK_TOKENS = 768;
    private static final JTokkitTokenCountEstimator TOKENS = new JTokkitTokenCountEstimator();
    private static final Pattern HEADING = Pattern.compile(" {0,3}(#{1,6})[ \\t]+(\\S.*)");
    private static final Pattern FENCE = Pattern.compile(" {0,3}(`{3,}+|~{3,}+)(.*)");

    @Override
    protected @NonNull List<String> splitText(@NonNull String text) {
        var chunks = new ArrayList<String>();
        var path = new ArrayList<Heading>();
        var body = new StringBuilder();
        String fence = null;
        var lines = text.lines().iterator();
        while (lines.hasNext()) {
            String line = lines.next();
            if (path.isEmpty() && body.isEmpty() && line.isBlank()) {
                continue;
            }
            var marker = FENCE.matcher(line);
            if (marker.matches()) {
                String run = marker.group(1);
                String suffix = marker.group(2);
                if (fence == null) {
                    if (run.startsWith("~") || !suffix.contains("`")) {
                        fence = run;
                    }
                } else if (run.startsWith(fence) && suffix.isBlank()) {
                    fence = null;
                }
                body.append(line).append('\n');
                continue;
            }

            var heading = HEADING.matcher(line);
            if (fence != null || !heading.matches()) {
                body.append(line).append('\n');
                continue;
            }

            int level = heading.group(1).length();
            // 只有标题的父节会随子节保留，只有标题的叶子节仍可独立检索。
            if (StringUtils.hasText(body) || (!path.isEmpty() && path.getLast().level() >= level)) {
                addSection(chunks, path, body);
            }
            body.setLength(0);
            while (!path.isEmpty() && path.getLast().level() >= level) {
                path.removeLast();
            }
            path.add(new Heading(level, line.strip()));
        }
        if (!path.isEmpty() || StringUtils.hasText(body)) {
            addSection(chunks, path, body);
        }
        return chunks;
    }

    private static void addSection(List<String> chunks, List<Heading> path, StringBuilder body) {
        var prefix = new StringBuilder();
        for (var heading : path) {
            prefix.append(heading.line()).append('\n');
        }
        String text = body.toString().stripTrailing();
        if (text.isEmpty()) {
            addBounded(chunks, "", prefix.toString().stripTrailing());
        } else {
            addBounded(chunks, prefix.toString(), text);
        }
    }

    private static void addBounded(List<String> chunks, String prefix, String body) {
        if (body.isBlank()) return;
        String chunk = prefix + body;
        if (TOKENS.estimate(chunk) <= MAX_CHUNK_TOKENS) {
            chunks.add(chunk);
            return;
        }
        // 标题本身过长时只保留一次，避免每次切分都重复超长前缀。
        if (TOKENS.estimate(prefix) > MAX_CHUNK_TOKENS / 2) {
            body = chunk;
            prefix = "";
        }
        // 在中间区域优先沿换行切分，单行 JSON 等则按 Unicode 码点切分。
        int middle = body.length() / 2;
        int newline = body.indexOf('\n', middle, middle + middle / 2);
        int cut = newline >= 0 ? newline + 1 : middle;
        if (Character.isLowSurrogate(body.charAt(cut))) cut++;
        // 围栏中的示例标题若恰好落在下一片开头，保留前导换行，避免被误读为章节名。
        if (newline >= 0 && HEADING.matcher(body).region(cut, body.length()).lookingAt()) {
            cut = newline;
        }
        addBounded(chunks, prefix, body.substring(0, cut));
        addBounded(chunks, prefix, body.substring(cut));
    }

    @Override
    public @NonNull List<Document> apply(@NonNull List<Document> documents) {
        var chunks = super.apply(documents);
        for (var chunk : chunks) {
            var titles = headingPath(chunk.getText());
            if (!titles.isEmpty()) {
                chunk.getMetadata().put("heading_path", String.join(" > ", titles));
                chunk.getMetadata().put("section_title", titles.getLast());
            }
        }
        return chunks;
    }

    /** 索引和聊天引用使用最具体的章节名，兼容旧的单标题切片。 */
    public static String sectionTitle(String text) {
        var titles = headingPath(text);
        return titles.isEmpty() ? null : titles.getLast();
    }

    private static List<String> headingPath(String text) {
        var titles = new ArrayList<String>();
        int level = 0;
        var lines = text.lines().iterator();
        while (lines.hasNext()) {
            var heading = HEADING.matcher(lines.next());
            if (!heading.matches() || heading.group(1).length() <= level) {
                break;
            }
            level = heading.group(1).length();
            titles.add(heading.group(2).stripTrailing());
        }
        return titles;
    }

    private record Heading(int level, String line) {}
}
