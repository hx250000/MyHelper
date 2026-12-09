package com.inshot.hx.myhelper.chat.service;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatContextBudgetTest {

    private static final String MESSAGE = "Estimate this message for the model input budget.";

    @Test
    void appliesInitialEstimationHeadroom() {
        var budget = new ChatContextBudget(8192);
        int rawEstimate = new JTokkitTokenCountEstimator().estimate(MESSAGE) + 4;

        int estimate = budget.estimateMessage(MESSAGE);

        assertTrue((long) estimate * 100 >= (long) rawEstimate * 105);
    }

    @Test
    void increasesEstimatesWhenActualPromptUsageIsHigher() {
        var budget = new ChatContextBudget(8192);
        int initialEstimate = budget.estimateMessage(MESSAGE);
        int actualTokens = initialEstimate * 2;

        budget.observePromptUsage(initialEstimate, actualTokens);

        int calibratedEstimate = budget.estimateMessage(MESSAGE);
        assertTrue(calibratedEstimate > initialEstimate);
        assertTrue((long) calibratedEstimate * 100 >= (long) actualTokens * 102);

        budget.observePromptUsage(calibratedEstimate, calibratedEstimate - 1);
        assertEquals(calibratedEstimate, budget.estimateMessage(MESSAGE));
    }

    @Test
    void ignoresMissingOrLowerActualUsage() {
        var budget = new ChatContextBudget(8192);
        int initialEstimate = budget.estimateMessage(MESSAGE);

        budget.observePromptUsage(initialEstimate, null);
        budget.observePromptUsage(initialEstimate, initialEstimate - 1);

        assertEquals(initialEstimate, budget.estimateMessage(MESSAGE));
    }
}
