package com.inshot.hx.myhelper.chat.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatPromptsTest {

    @Test
    void insertsUserAndReferenceTextLiterallyWithoutRenderingItAgain() {
        String question = "{{historySection}}，价格 $100，路径 C:\\temp";
        String reference = "{{content}}，折扣 10%";

        String prompt = new ChatPrompts().currentQuestion(question, "", reference);

        assertTrue(prompt.contains("<current_question>\n" + question + "\n</current_question>"));
        assertTrue(prompt.contains(reference + "\n</related_history>"));
        assertFalse(prompt.contains("<knowledge_references>"));
    }
}
