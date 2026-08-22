package com.llmbase.llm;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.kissweb.json.JSONObject;

import static org.junit.jupiter.api.Assertions.*;

class LlmClientTest {

    @AfterEach
    void cleanup() {
        MockLlmClient.clearFixtures();
    }

    @Test
    void mockIntentClassificationIsDeterministic() throws Exception {
        MockLlmClient mock = new MockLlmClient();
        assertEquals("question", mock.classifyIntent("What changed this week?", null).getString("intent"));
        assertEquals("system_question", mock.classifyIntent("What is this system?", null).getString("intent"));
        assertEquals("remember", mock.classifyIntent("My name is Blake.", null).getString("intent"));
        assertEquals("unknown", mock.classifyIntent("Fnord the wibble", null).getString("intent"));
        //  Same input, same answer — deterministic.
        assertEquals(mock.classifyIntent("Show me what you remember", null).toString(),
                mock.classifyIntent("Show me what you remember", null).toString());
    }

    @Test
    void mockFixturesOverrideTheRules() throws Exception {
        JSONObject fixture = new JSONObject();
        fixture.put("intent", "question");
        fixture.put("confidence", 0.42);
        MockLlmClient.register("classifyIntent", "special phrase", fixture);
        MockLlmClient mock = new MockLlmClient();
        JSONObject out = mock.classifyIntent("This special phrase goes through the fixture", null);
        assertEquals(0.42, out.getDouble("confidence"), 0.0001);
        //  Unmatched input still uses the deterministic rules.
        assertEquals("unknown", mock.classifyIntent("Fnord the wibble", null).getString("intent"));
    }

    @Test
    void validationRetriesOnceThenFailsSafe() throws Exception {
        //  A fake provider that returns garbage first, valid JSON second.
        AtomicInteger calls = new AtomicInteger();
        AbstractLlmClient flaky = new AbstractLlmClient() {
            @Override
            protected String rawComplete(String systemPrompt, String userPrompt) {
                if (calls.incrementAndGet() == 1)
                    return "I think the intent is probably a question?";
                //  The retry prompt must carry the validation feedback.
                assertTrue(userPrompt.contains("previous answer was invalid"));
                return "{\"intent\":\"question\"}";
            }
            @Override
            public String getProviderName() { return "flaky-test"; }
            @Override
            public boolean isLocal() { return true; }
        };
        assertEquals("question", flaky.classifyIntent("what is up?", null).getString("intent"));
        assertEquals(2, calls.get());

        //  Always-garbage provider fails safe with LlmException.
        AbstractLlmClient broken = new AbstractLlmClient() {
            @Override
            protected String rawComplete(String systemPrompt, String userPrompt) { return "no json here"; }
            @Override
            public String getProviderName() { return "broken-test"; }
            @Override
            public boolean isLocal() { return true; }
        };
        assertThrows(LlmException.class, () -> broken.classifyIntent("hello", null));
    }

    @Test
    void externalProviderIsRefusedBusinessDataByDefault() {
        //  LlmBaseExternalLlmAllowed defaults to false; a non-local provider must refuse.
        AbstractLlmClient external = new AbstractLlmClient() {
            @Override
            protected String rawComplete(String systemPrompt, String userPrompt) {
                fail("must not be called");
                return null;
            }
            @Override
            public String getProviderName() { return "cloud-test"; }
            @Override
            public boolean isLocal() { return false; }
        };
        LlmException e = assertThrows(LlmException.class,
                () -> external.classifyIntent("Sensitive contract text", null));
        assertTrue(e.getMessage().contains("non-local"));
    }

    @Test
    void clientRequiresATenantContext() {
        LlmClients.reset();
        //  There is no installation-wide fallback: without a tenant context (and its
        //  configured settings) LLM use is refused.
        assertThrows(LlmNotConfiguredException.class, LlmClients::get);
        LlmClients.reset();
    }

    @Test
    void mockRenderAnswerPassesThrough() throws Exception {
        JSONObject result = new JSONObject();
        result.put("answer", "Your name is Blake.");
        assertEquals("Your name is Blake.", new MockLlmClient().renderUserAnswer(result));
    }
}
