package com.inshot.hx.myhelper.service;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.TokenCountBatchingStrategy;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;

import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownChunkerTest {

    private final MarkdownChunker chunker = new MarkdownChunker();

    @Test
    void keepsPreambleAndSectionBodiesOnceWithTheirOwnHeadingPaths() {
        var source = new Document("开篇说明\n\n# 网络\n简介\n\n## DNS\n域名解析\n### 缓存\n详情\n\n   ##\tTCP\n传输协议\n",
                Map.of("source", "network.md", "knowledge_type", "private", "owner_id", "user-a"));

        var chunks = chunker.split(source);

        assertThat(chunks).extracting(Document::getText).containsExactly(
                "开篇说明", "# 网络\n简介", "# 网络\n## DNS\n域名解析",
                "# 网络\n## DNS\n### 缓存\n详情", "# 网络\n##\tTCP\n传输协议");
        assertThat(chunks).allSatisfy(chunk ->
                assertThat(chunk.getMetadata()).containsAllEntriesOf(source.getMetadata()));
        assertThat(chunks.getFirst().getMetadata()).doesNotContainKeys("section_title", "heading_path");
        assertThat(chunks.get(3).getMetadata()).containsEntry("heading_path", "网络 > DNS > 缓存")
                .containsEntry("section_title", "缓存").containsEntry("chunk_index", 3)
                .containsEntry("total_chunks", 5);
        assertThat(chunks.getLast().getMetadata()).containsEntry("heading_path", "网络 > TCP");
    }

    @Test
    void keepsOnlyActualAncestorsWhenLevelsAreSkippedOrReset() {
        var text = "# A\n\n## B\n### C\n#### D\n##### E\n###### F\n正文\n#### G\n更多\n# H\n### I\n最后";

        assertThat(chunker.splitText(text)).containsExactly(
                "# A\n## B\n### C\n#### D\n##### E\n###### F\n正文",
                "# A\n## B\n### C\n#### G\n更多",
                "# H\n### I\n最后");
    }

    @Test
    void handlesHeadingOnlyLeavesAndDocumentsWithoutHeadings() {
        assertThat(chunker.splitText("## 前言\n## 结语")).containsExactly("## 前言", "## 结语");
        var text = "普通文本\n##没有空格\n    ## 缩进四格\n####### 七级\n##  ";
        assertThat(chunker.splitText(text)).containsExactly(text.stripTrailing());
        assertThat(chunker.splitText(" \t\n")).isEmpty();
    }

    @Test
    void splitsHeadinglessExportsIntoOrderedChunksAcceptedBySpringAi() {
        String text = "{\n" + "  \"text\": \"索引记录 0123456789abcdef\",\n".repeat(1200) + "}";
        var source = new Document(text, Map.of("source", "export.md", "owner_id", "user-a"));
        var chunks = chunker.split(source);

        assertThat(new TokenCountBatchingStrategy().batch(chunks)).hasSizeGreaterThan(1);
        assertThat(chunks.stream().map(Document::getText).collect(Collectors.joining())).isEqualTo(text);
        for (int i = 0; i < chunks.size(); i++) {
            var chunk = chunks.get(i);
            assertThat(chunk.getMetadata()).containsAllEntriesOf(source.getMetadata())
                    .containsEntry("chunk_index", i).containsEntry("total_chunks", chunks.size())
                    .doesNotContainKeys("heading_path", "section_title");
            if (i < chunks.size() - 1) assertThat(chunk.getText()).endsWith("\n");
        }
    }

    @Test
    void splitsLongLinesWithoutBreakingUnicodeAndCountsRepeatedHeadings() {
        String prefix = "# 网络\n## DNS\n";
        String body = "解析🌐".repeat(3000) + "尾";
        var chunks = chunker.split(new Document(prefix + body));
        var estimator = new JTokkitTokenCountEstimator();

        assertThat(chunks).hasSizeGreaterThan(1).allSatisfy(chunk -> {
            assertThat(chunk.getText()).startsWith(prefix).doesNotContain("�");
            assertThat(estimator.estimate(chunk.getText())).isLessThanOrEqualTo(768);
            assertThat(chunk.getMetadata()).containsEntry("heading_path", "网络 > DNS")
                    .containsEntry("section_title", "DNS");
        });
        assertThat(chunks.stream().map(chunk -> chunk.getText().substring(prefix.length()))
                .collect(Collectors.joining())).isEqualTo(body);
    }

    @Test
    void keepsCodeExamplesOutOfHeadingPathsAcrossChunkBoundaries() {
        String body = "```md\n" + "## 示例标题\n".repeat(1000) + "```";
        var chunks = chunker.split(new Document("# 手册\n" + body));

        assertThat(chunks).hasSizeGreaterThan(1).allSatisfy(chunk ->
                assertThat(chunk.getMetadata()).containsEntry("heading_path", "手册"));
        assertThat(chunks.stream().map(chunk -> chunk.getText().substring("# 手册\n".length()))
                .collect(Collectors.joining())).isEqualTo(body);
    }

    @Test
    void splitsOversizedHeadingWithoutRepeatingItOrLosingContent() {
        String text = "# " + "超长标题".repeat(1000) + "\n正文";
        var chunks = chunker.splitText(text);
        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(String.join("", chunks)).isEqualTo(text);
    }

    @Test
    void ignoresHeadingLikeLinesInsideFencesIncludingShorterAndUnclosedFences() {
        var example = "# 手册\n````md\n## 示例\n```\n# 代码\n````\n~~~sh\n# 注释\n~~~~";
        var last = "## 下一节\n```\n# 未闭合";
        assertThat(chunker.splitText(example + "\n" + last)).containsExactly(example, "# 手册\n" + last);
    }

    @Test
    void usesTheDeepestLeadingHeadingForReferencesAndSupportsLegacyChunks() {
        assertThat(MarkdownChunker.sectionTitle("# 网络\r\n  ## DNS\r\n### 缓存  \r\n正文")).isEqualTo("缓存");
        assertThat(MarkdownChunker.sectionTitle("  ## DNS 缓存  \r\n正文")).isEqualTo("DNS 缓存");
        assertThat(MarkdownChunker.sectionTitle("正文\n## DNS")).isNull();
        assertThat(MarkdownChunker.sectionTitle("### DNS")).isEqualTo("DNS");
    }
}
