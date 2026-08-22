package com.llmbase.llm;

import org.junit.jupiter.api.Test;

import org.kissweb.json.JSONObject;

import com.llmbase.llm.LlmJsonValidator.FieldType;
import com.llmbase.llm.LlmJsonValidator.Spec;

import static org.junit.jupiter.api.Assertions.*;

class LlmJsonValidatorTest {

    private final Spec intentSpec = new Spec()
            .require("intent", FieldType.STRING)
            .allow("confidence", FieldType.NUMBER);

    @Test
    void extractsPlainJson() throws Exception {
        JSONObject j = LlmJsonValidator.parseAndValidate("{\"intent\":\"question\",\"confidence\":0.9}", intentSpec);
        assertEquals("question", j.getString("intent"));
    }

    @Test
    void extractsFencedJsonWithProse() throws Exception {
        String raw = "Here is my answer:\n```json\n{\"intent\":\"create_case\"}\n```\nHope that helps!";
        //  Prose before the fence: the extractor finds the first JSON object either way.
        JSONObject j = LlmJsonValidator.parseAndValidate(raw, intentSpec);
        assertEquals("create_case", j.getString("intent"));
    }

    @Test
    void extractsJsonEmbeddedInProse() throws Exception {
        String raw = "Sure! {\"intent\":\"question\",\"note\":\"braces } in { strings are fine\"} — done.";
        JSONObject j = LlmJsonValidator.parseAndValidate(raw, intentSpec);
        assertEquals("question", j.getString("intent"));
    }

    @Test
    void missingRequiredFieldFails() {
        LlmException e = assertThrows(LlmException.class,
                () -> LlmJsonValidator.parseAndValidate("{\"confidence\":0.5}", intentSpec));
        assertTrue(e.getMessage().contains("intent"));
    }

    @Test
    void wrongTypeFails() {
        LlmException e = assertThrows(LlmException.class,
                () -> LlmJsonValidator.parseAndValidate("{\"intent\": 42}", intentSpec));
        assertTrue(e.getMessage().contains("intent"));
    }

    @Test
    void garbageFails() {
        assertThrows(LlmException.class, () -> LlmJsonValidator.parseAndValidate("I cannot help with that.", intentSpec));
        assertThrows(LlmException.class, () -> LlmJsonValidator.parseAndValidate("", intentSpec));
        assertThrows(LlmException.class, () -> LlmJsonValidator.parseAndValidate("{\"intent\": \"x\"", intentSpec));
    }
}
