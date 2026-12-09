package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.chat.persistence.HistoryTurnEmbedding;
import com.inshot.hx.myhelper.chat.persistence.HistoryTurnEmbeddingRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/** Reuses embeddings of already authorized history turns. The question itself is never cached. */
@Slf4j
@Service
public class HistoryEmbeddingCache {

    private static final int MAX_VECTOR_BYTES = 65_535; // MySQL BLOB limit

    private final HistoryTurnEmbeddingRepository repository;
    private final String cacheVersion;
    private final String configuredBaseUrl;

    public HistoryEmbeddingCache(HistoryTurnEmbeddingRepository repository,
                                 @Value("${myhelper.chat.history-embedding-cache-version:1}") String cacheVersion,
                                 @Value("${spring.ai.openai.embedding.base-url:${spring.ai.openai.base-url:}}")
                                 String configuredBaseUrl) {
        this.repository = repository;
        this.cacheVersion = cacheVersion;
        this.configuredBaseUrl = configuredBaseUrl;
    }

    /** Returns the question vector followed by turn vectors in the original input order. */
    List<float[]> embed(EmbeddingModel model, String query, List<Turn> turns) {
        String namespace = cacheNamespace(model);
        var slots = IntStream.range(0, turns.size()).mapToObj(i -> {
            Turn turn = turns.get(i);
            String fingerprint = namespace == null || turn.assistantMessageId() == null ? null
                    : sha256(namespace + "\0" + turn.text());
            return new Slot(i + 1, turn, fingerprint);
        }).toList();

        var cached = load(slots);
        var vectors = new float[turns.size() + 1][];
        var misses = new ArrayList<Slot>();
        for (Slot slot : slots) {
            var entry = cached.get(slot.turn().assistantMessageId());
            float[] vector = entry != null && entry.getInputFingerprint().equals(slot.fingerprint())
                    ? decode(entry.getEmbedding()) : null;
            if (vector == null) misses.add(slot);
            else vectors[slot.index()] = vector;
        }

        var texts = new ArrayList<String>(misses.size() + 1);
        texts.add(query);
        misses.stream().map(slot -> slot.turn().text()).forEach(texts::add);
        var embedded = embedBatch(model, texts);
        vectors[0] = embedded.getFirst();
        int dimensions = vectors[0].length;
        var writes = new ArrayList<HistoryTurnEmbedding>();
        fillMisses(misses, embedded.subList(1, embedded.size()), dimensions, vectors, writes);

        // A provider can change the dimension behind an unchanged model name. Repair stale rows instead of comparing them.
        var stale = slots.stream().filter(slot -> vectors[slot.index()].length != dimensions).toList();
        if (!stale.isEmpty()) {
            var repaired = embedBatch(model, stale.stream().map(slot -> slot.turn().text()).toList());
            fillMisses(stale, repaired, dimensions, vectors, writes);
        }
        save(writes);

        int embeddedTurns = misses.size() + stale.size();
        log.info("history_embedding_cache candidates={} hits={} embeddedHistoryTurns={} embeddingInputs={}",
                slots.size(), slots.size() - embeddedTurns, embeddedTurns, 1 + embeddedTurns);
        return Arrays.asList(vectors);
    }

    private Map<Long, HistoryTurnEmbedding> load(List<Slot> slots) {
        var ids = slots.stream().filter(slot -> slot.fingerprint() != null)
                .map(slot -> slot.turn().assistantMessageId()).distinct().toList();
        var result = new HashMap<Long, HistoryTurnEmbedding>();
        if (ids.isEmpty()) return result;

        try {
            repository.findAllById(ids).forEach(entry -> result.put(entry.getAssistantMessageId(), entry));
        } catch (DataAccessException exception) {
            log.warn("历史向量缓存读取失败，将重新计算，exceptionType={}", exception.getClass().getSimpleName());
        }
        return result;
    }

    private void save(List<HistoryTurnEmbedding> writes) {
        if (writes.isEmpty()) return;
        try {
            repository.saveAllAndFlush(writes);
        } catch (DataAccessException exception) {
            // The freshly computed vectors are still usable for this request.
            log.warn("历史向量缓存写入失败，本次检索继续，exceptionType={}", exception.getClass().getSimpleName());
        }
    }

    private String cacheNamespace(EmbeddingModel model) {
        // Only reuse vectors when the embedding endpoint and model are identifiable. Never include the API key.
        if (!(model instanceof OpenAiEmbeddingModel openAi)) return null;
        var options = openAi.getOptions();
        if (options == null || options.getModel() == null || options.getModel().isBlank()) return null;
        // Spring AI auto-configuration gives the URL to its client, not to the model's options.
        String baseUrl = options.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) baseUrl = configuredBaseUrl;
        return String.join("\0", "openai-compatible", cacheVersion, baseUrl,
                options.getModel(), String.valueOf(options.getDimensions()));
    }

    private static List<float[]> embedBatch(EmbeddingModel model, List<String> texts) {
        var embeddings = model.embed(texts);
        if (embeddings.size() != texts.size()) {
            throw new IllegalStateException("Embedding 模型返回的向量数量与输入数量不一致");
        }
        if (embeddings.stream().anyMatch(vector -> !isUsable(vector))) {
            throw new IllegalStateException("Embedding 模型返回了无效向量");
        }
        return embeddings;
    }

    private static void fillMisses(List<Slot> slots, List<float[]> embedded, int dimensions,
                                   float[][] vectors, List<HistoryTurnEmbedding> writes) {
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            var vector = embedded.get(i);
            if (vector.length != dimensions) {
                throw new IllegalStateException("Embedding 模型返回的向量维度不一致");
            }
            vectors[slot.index()] = vector;
            if (slot.fingerprint() != null && vector.length <= MAX_VECTOR_BYTES / Float.BYTES) {
                var bytes = ByteBuffer.allocate(vector.length * Float.BYTES);
                bytes.asFloatBuffer().put(vector);
                writes.add(new HistoryTurnEmbedding(slot.turn().assistantMessageId(), slot.fingerprint(), bytes.array()));
            }
        }
    }

    private static float[] decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length % Float.BYTES != 0) return null;
        var vector = new float[bytes.length / Float.BYTES];
        ByteBuffer.wrap(bytes).asFloatBuffer().get(vector);
        return isUsable(vector) ? vector : null;
    }

    private static boolean isUsable(float[] vector) {
        if (vector == null) return false;
        boolean nonZero = false;
        for (float value : vector) {
            if (!Float.isFinite(value)) return false;
            nonZero |= value != 0;
        }
        return nonZero;
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    record Turn(Long assistantMessageId, String text) {
    }

    private record Slot(int index, Turn turn, String fingerprint) {
    }
}
