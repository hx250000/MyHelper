package com.inshot.hx.myhelper.chat.service;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** 限制单次访问token使用量 */
@Component
public class ChatContextBudget {

    // 估算消息的token数，初始估算值会有一定的头部空间，避免低估。
    private static final int INITIAL_ESTIMATION_FACTOR_PERCENT = 105;
    private static final int CALIBRATION_HEADROOM_PERCENT = 2;
    private static final int PER_MESSAGE_OVERHEAD = 4;
    private final int maxInputTokens;
    // 估算值的百分比，初始为105%，随着模型返回的实际用量校准后续请求。
    private final AtomicInteger estimationFactorPercent =
            new AtomicInteger(INITIAL_ESTIMATION_FACTOR_PERCENT);

    private final JTokkitTokenCountEstimator estimator = new JTokkitTokenCountEstimator();

    public ChatContextBudget(@Value("${myhelper.chat.max-input-tokens}") int maxInputTokens) {
        if (maxInputTokens <= PER_MESSAGE_OVERHEAD) {
            throw new IllegalArgumentException("myhelper.chat.max-input-tokens 必须大于 " + PER_MESSAGE_OVERHEAD);
        }
        this.maxInputTokens = maxInputTokens;
    }

    public int requireQuestionFits(String question) {
        int tokens = estimateMessage(question);
        if (tokens > maxInputTokens) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "本次问题超出模型输入预算，请缩短后重试");
        }
        return tokens;
    }

    /** 保留预算内最近的完整问答，返回顺序由老到新。 */
    public HistorySelection fitHistory(List<Message> history, int currentMessageTokens) {
        if (history.size() % 2 != 0) {
            throw new IllegalArgumentException("模型历史必须由完整问答组成");
        }

        int initialBudget = remainAfter(currentMessageTokens);
        int remaining = initialBudget;
        int start = history.size();
        while (start >= 2) {
            int turnTokens = estimateMessage(history.get(start - 2).getText())
                    + estimateMessage(history.get(start - 1).getText());
            if (turnTokens > remaining) {
                break;
            }
            remaining -= turnTokens;
            start -= 2;
        }
        return new HistorySelection(history.subList(start, history.size()), initialBudget - remaining);
    }

    public record HistorySelection(List<Message> messages, int estimatedTokens) {
    }

    public int estimateMessage(String content) {
        int estimatedTokens = estimator.estimate(content) + PER_MESSAGE_OVERHEAD;
        return scaleCeiling(estimatedTokens, estimationFactorPercent.get());
    }

    /** 用模型返回的实际输入用量校准后续请求；校准只提高估算，不降低预算保护。 */
    public void observePromptUsage(int estimatedTokens, Integer actualTokens) {
        if (estimatedTokens <= 0 || actualTokens == null || actualTokens <= estimatedTokens) {
            return;
        }

        int currentFactor = estimationFactorPercent.get();
        long requiredFactor = ((long) actualTokens * currentFactor * (100 + CALIBRATION_HEADROOM_PERCENT)
                + (long) estimatedTokens * 100 - 1) / ((long) estimatedTokens * 100);
        int calibratedFactor = (int) Math.min(Integer.MAX_VALUE, requiredFactor);
        estimationFactorPercent.accumulateAndGet(calibratedFactor, Math::max);
    }

    private static int scaleCeiling(int tokens, int factorPercent) {
        long scaled = ((long) tokens * factorPercent + 99) / 100;
        return (int) Math.min(Integer.MAX_VALUE, scaled);
    }

    public int remainAfter(int token) {
        return maxInputTokens - token;
    }
}
