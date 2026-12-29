package com.llmbase;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConfigTest {

    private Config config(Map<String, String> values) {
        return new Config(values::get);
    }

    private Config emptyConfig() {
        return config(new HashMap<>());
    }

    @Test
    void defaultsWhenNoKeysPresent() {
        Config cfg = emptyConfig();
        assertEquals(120, cfg.getTimeoutSeconds());
        assertEquals(2048, cfg.getMaxTokens());
        assertEquals(0.2, cfg.getTemperature(), 0.0001);
        assertFalse(cfg.isVectorEnabled());
        assertEquals("metadata", cfg.getPromptLogging());
        assertFalse(cfg.isExternalLlmAllowed());
    }

    @Test
    void explicitValuesAreUsed() {
        Map<String, String> m = new HashMap<>();
        m.put("LlmBaseTimeoutSeconds", "300");
        m.put("LlmBaseMaxTokens", "4096");
        m.put("LlmBaseTemperature", "0.7");
        m.put("LlmBaseVectorEnabled", "true");
        m.put("LlmBasePromptLogging", "FULL");
        Config cfg = config(m);
        assertEquals(300, cfg.getTimeoutSeconds());
        assertEquals(4096, cfg.getMaxTokens());
        assertEquals(0.7, cfg.getTemperature(), 0.0001);
        assertTrue(cfg.isVectorEnabled());
        assertEquals("full", cfg.getPromptLogging());   // normalized to lowercase
    }

    @Test
    void emptyAndBlankValuesFallBackToDefaults() {
        Map<String, String> m = new HashMap<>();
        m.put("LlmBasePromptLogging", "");
        m.put("LlmBaseTimeoutSeconds", "   ");
        m.put("LlmBaseTemperature", "");
        Config cfg = config(m);
        assertEquals("metadata", cfg.getPromptLogging());
        assertEquals(120, cfg.getTimeoutSeconds());
        assertEquals(0.2, cfg.getTemperature(), 0.0001);
    }

    @Test
    void invalidNumbersFallBackToDefaults() {
        Map<String, String> m = new HashMap<>();
        m.put("LlmBaseTimeoutSeconds", "abc");
        m.put("LlmBaseMaxTokens", "12.5");
        m.put("LlmBaseTemperature", "hot");
        Config cfg = config(m);
        assertEquals(120, cfg.getTimeoutSeconds());
        assertEquals(2048, cfg.getMaxTokens());
        assertEquals(0.2, cfg.getTemperature(), 0.0001);
    }

    @Test
    void booleanVariantsAreAccepted() {
        assertTrue(config(mapOf("LlmBaseVectorEnabled", "TRUE")).isVectorEnabled());
        assertTrue(config(mapOf("LlmBaseVectorEnabled", "Yes")).isVectorEnabled());
        assertTrue(config(mapOf("LlmBaseVectorEnabled", "1")).isVectorEnabled());
        assertFalse(config(mapOf("LlmBaseVectorEnabled", "No")).isVectorEnabled());
        assertFalse(config(mapOf("LlmBaseVectorEnabled", "0")).isVectorEnabled());
        // Unrecognized boolean text falls back to the default.
        assertFalse(config(mapOf("LlmBaseVectorEnabled", "maybe")).isVectorEnabled());
    }

    @Test
    void valuesAreTrimmed() {
        Map<String, String> m = new HashMap<>();
        m.put("LlmBasePromptLogging", "  FULL  ");
        m.put("LlmBaseTimeoutSeconds", " 60 ");
        Config cfg = config(m);
        assertEquals("full", cfg.getPromptLogging());
        assertEquals(60, cfg.getTimeoutSeconds());
    }

    private Map<String, String> mapOf(String key, String value) {
        Map<String, String> m = new HashMap<>();
        m.put(key, value);
        return m;
    }
}
