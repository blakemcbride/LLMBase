package com.llmbase.llm;

import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.kissweb.database.Connection;
import org.kissweb.database.Record;
import org.kissweb.json.JSONObject;
import org.kissweb.restServer.MainServlet;

import com.llmbase.TestDb;
import com.llmbase.tenant.TenantInfo;
import com.llmbase.tenant.TenantRegistry;
import com.llmbase.tenant.TenantSchema;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Per-tenant LLM provider configuration (Phase 25): the llm_settings row (V016),
 * validation (chat AND embeddings are both required), the per-tenant client factory,
 * the configuration gate, and the per-tenant external-consent guard.
 */
class TenantLlmSettingsTest {

    private static Connection db;

    @BeforeAll
    static void setup() throws Exception {
        TestDb.init();
        db = TestDb.connect();
    }

    @AfterAll
    static void teardown() throws Exception {
        if (db != null)
            db.close();
    }

    @BeforeEach
    void startUnconfigured() throws Exception {
        //  These tests exercise the unconfigured/misconfigured states, so each starts
        //  without the standard seeded settings row.
        TenantSchema.use(db, TestDb.tenant1());
        db.execute("delete from llm_settings");
        db.commit();
        TenantSchema.reset(db);
        LlmClients.reset();
    }

    @AfterEach
    void cleanup() throws Exception {
        TenantRegistry.clearCurrent();
        LlmClients.reset();
        //  Remove any settings row the test wrote and restore the standard seeded
        //  settings for whoever runs next.
        db.rollback();
        TenantSchema.use(db, TestDb.tenant1());
        db.execute("delete from llm_settings");
        db.commit();
        TenantSchema.reset(db);
        TestDb.seedMockLlmSettings(db, TestDb.tenant1());
    }

    private static void saveRow(Connection db, String provider, String model, String url,
                                String apiKey, String externalAllowed) throws Exception {
        Record rec = db.newRecord("llm_settings");
        rec.set("id", 1);
        rec.set("provider", provider);
        rec.set("model", model);
        rec.set("server_url", url);
        rec.set("api_key", apiKey);
        rec.set("external_allowed", externalAllowed);
        //  The system requires an embeddings provider too; the mock keeps these
        //  chat-focused tests valid.
        rec.set("embedding_provider", "mock");
        rec.addRecord();
        db.commit();
    }

    @Test
    void unconfiguredTenantLoadsNull() throws Exception {
        TenantSchema.use(db, TestDb.tenant1());
        assertNull(TenantLlmSettings.load(db));
    }

    @Test
    void settingsRoundTrip() throws Exception {
        TenantSchema.use(db, TestDb.tenant1());
        Record rec = db.newRecord("llm_settings");
        rec.set("id", 1);
        rec.set("provider", "anthropic");
        rec.set("model", "claude-sonnet-4-5");
        rec.set("api_key", "sk-test-123");
        rec.set("timeout_seconds", 90);
        rec.set("max_tokens", 1024);
        rec.set("temperature", 0.5);
        rec.set("external_allowed", "Y");
        rec.set("embedding_provider", "ollama");
        rec.set("embedding_model", "nomic-embed-text");
        rec.set("embedding_url", "http://localhost:11434");
        rec.addRecord();
        db.commit();

        TenantLlmSettings s = TenantLlmSettings.load(db);
        assertNotNull(s);
        assertEquals("anthropic", s.getProvider());
        assertEquals("claude-sonnet-4-5", s.getModel());
        assertEquals("sk-test-123", s.getApiKey());
        assertEquals(90, s.getTimeoutSeconds());
        assertEquals(1024, s.getMaxTokens());
        assertEquals(0.5, s.getTemperature(), 0.0001);
        assertTrue(s.isExternalAllowed());
        assertEquals("ollama", s.getEmbeddingProvider());
        assertEquals("nomic-embed-text", s.getEmbeddingModel());
        assertEquals("http://localhost:11434", s.getEmbeddingUrl());
        assertTrue(s.isValid(), String.join("; ", s.validate()));
    }

    @Test
    void unsetNumericKnobsFallBackToGlobalDefaults() throws Exception {
        TenantSchema.use(db, TestDb.tenant1());
        saveRow(db, "ollama", "llama3", "", "", "N");
        TenantLlmSettings s = TenantLlmSettings.load(db);
        assertNotNull(s);
        assertNull(s.rawTimeoutSeconds());
        //  Empty test environment: the Config defaults apply.
        assertEquals(120, s.getTimeoutSeconds());
        assertEquals(2048, s.getMaxTokens());
        assertEquals(0.2, s.getTemperature(), 0.0001);
    }

    @Test
    void validationCatchesTheUsualMistakes() {
        //  Cloud provider missing everything it needs (plus no embeddings provider).
        TenantLlmSettings s = new TenantLlmSettings("openai", "", "", "",
                null, null, null, false, "", "", "", "");
        List<String> problems = s.validate();
        assertEquals(4, problems.size());   // key, model, consent, embeddings
        assertEquals(3, s.validateChat().size());

        //  Ollama needs a model.
        s = new TenantLlmSettings("ollama", "", "", "", null, null, null, false, "", "", "", "");
        assertEquals(1, s.validateChat().size());

        //  The chat mock needs nothing itself, but an embeddings provider is required.
        s = new TenantLlmSettings("mock", "", "", "", null, null, null, false, "", "", "", "");
        assertTrue(s.isChatValid());
        assertFalse(s.isValid());
        assertEquals(1, s.validateEmbeddings().size());

        //  Mock chat + mock embeddings is fully valid (the offline configuration).
        s = new TenantLlmSettings("mock", "", "", "", null, null, null, false,
                "mock", "", "", "");
        assertTrue(s.isValid());

        //  No provider at all.
        s = new TenantLlmSettings("", "", "", "", null, null, null, false, "", "", "", "");
        assertFalse(s.isValid());

        //  Embeddings: anthropic is not an embeddings provider; openai needs a key.
        s = new TenantLlmSettings("mock", "", "", "", null, null, null, false,
                "anthropic", "some-model", "", "");
        assertFalse(s.isValid());
        s = new TenantLlmSettings("mock", "", "", "", null, null, null, false,
                "openai", "text-embedding-3-small", "", "");
        assertEquals(1, s.validate().size());
        s = new TenantLlmSettings("mock", "", "", "", null, null, null, false,
                "openai", "text-embedding-3-small", "", "sk-embed");
        assertTrue(s.isValid());
    }

    @Test
    void factoryBuildsTheRightClient() {
        assertEquals("mock", LlmClients.createForTest(
                new TenantLlmSettings("mock", "", "", "", null, null, null, false, "", "", "", ""))
                .getProviderName());
        assertEquals("ollama", LlmClients.createForTest(
                new TenantLlmSettings("ollama", "llama3", "", "", null, null, null, false, "", "", "", ""))
                .getProviderName());
        assertEquals("openai", LlmClients.createForTest(
                new TenantLlmSettings("openai", "gpt-4o", "", "k", null, null, null, true, "", "", "", ""))
                .getProviderName());
        assertEquals("anthropic", LlmClients.createForTest(
                new TenantLlmSettings("anthropic", "claude-sonnet-4-5", "", "k", null, null, null, true, "", "", "", ""))
                .getProviderName());
        assertEquals("openrouter", LlmClients.createForTest(
                new TenantLlmSettings("openrouter", "meta/llama-3", "", "k", null, null, null, true, "", "", "", ""))
                .getProviderName());
        //  Local vs cloud.
        assertTrue(TenantLlmSettings.isLocalProvider("mock"));
        assertTrue(TenantLlmSettings.isLocalProvider("ollama"));
        assertFalse(TenantLlmSettings.isLocalProvider("openai"));
    }

    @Test
    void tenantGetsItsConfiguredClient() throws Exception {
        TenantSchema.use(db, TestDb.tenant1());
        saveRow(db, "mock", "", "", "", "N");
        TenantInfo ti = TenantRegistry.getById(TestDb.tenant1());
        TenantRegistry.setCurrent(ti);
        LlmClients.ensureLoaded(db, ti);
        assertEquals("mock", LlmClients.get().getProviderName());
    }

    @Test
    void unconfiguredTenantIsRefused() throws Exception {
        //  No settings row: LLM use is refused — there is no installation-wide fallback.
        TenantSchema.use(db, TestDb.tenant1());
        TenantInfo ti = TenantRegistry.getById(TestDb.tenant1());
        TenantRegistry.setCurrent(ti);
        LlmClients.ensureLoaded(db, ti);
        LlmNotConfiguredException ex =
                assertThrows(LlmNotConfiguredException.class, LlmClients::get);
        assertTrue(ex.getMessage().contains("LLM Settings"));
        //  A fully configured tenant gets its client.
        saveRow(db, "mock", "", "", "", "N");
        LlmClients.reset(ti.getTenantId());
        LlmClients.ensureLoaded(db, ti);
        assertEquals("mock", LlmClients.get().getProviderName());
    }

    @Test
    void noTenantContextIsRefused() {
        TenantRegistry.clearCurrent();
        assertThrows(LlmNotConfiguredException.class, LlmClients::get);
    }

    @Test
    void invalidSettingsCountAsUnconfigured() throws Exception {
        TenantSchema.use(db, TestDb.tenant1());
        saveRow(db, "openai", "", "", "", "N");   // cloud with no key/model/consent
        TenantInfo ti = TenantRegistry.getById(TestDb.tenant1());
        TenantRegistry.setCurrent(ti);
        LlmClients.ensureLoaded(db, ti);
        assertThrows(LlmNotConfiguredException.class, LlmClients::get);
    }

    @Test
    void embeddingsProblemsBlockTheClient() throws Exception {
        //  The system needs both LLMs: a broken embeddings section gates the client
        //  even when the chat section alone is fine.
        TenantSchema.use(db, TestDb.tenant1());
        Record rec = db.newRecord("llm_settings");
        rec.set("id", 1);
        rec.set("provider", "mock");
        rec.set("external_allowed", "N");
        rec.set("embedding_provider", "openai");   // missing model and key
        rec.addRecord();
        db.commit();

        TenantLlmSettings s = TenantLlmSettings.load(db);
        assertTrue(s.isChatValid());
        assertFalse(s.isValid());
        assertEquals(2, s.validateEmbeddings().size());

        TenantInfo ti = TenantRegistry.getById(TestDb.tenant1());
        TenantRegistry.setCurrent(ti);
        LlmClients.ensureLoaded(db, ti);
        LlmNotConfiguredException ex =
                assertThrows(LlmNotConfiguredException.class, LlmClients::get);
        assertTrue(ex.getMessage().contains("embeddings"), ex.getMessage());
    }

    @Test
    void mockEmbeddingsAreDeterministic() throws Exception {
        TenantLlmSettings s = new TenantLlmSettings("mock", "", "", "",
                null, null, null, false, "mock", "", "", "");
        double[] a = Embeddings.embed(s, "the same text");
        double[] b = Embeddings.embed(s, "the same text");
        double[] c = Embeddings.embed(s, "different text");
        assertArrayEquals(a, b);
        assertEquals(8, a.length);
        assertFalse(java.util.Arrays.equals(a, c));
    }

    @Test
    void embedRequiresAConfiguredProvider() {
        TenantLlmSettings none = new TenantLlmSettings("mock", "", "", "",
                null, null, null, false, "", "", "", "");
        LlmException ex = assertThrows(LlmException.class,
                () -> Embeddings.embed(none, "hello"));
        assertTrue(ex.getMessage().contains("No embeddings provider"), ex.getMessage());
    }

    @Test
    void cloudProviderRefusesBusinessDataWithoutConsent() {
        //  Constructed directly (validation would normally block saving this), the
        //  runtime guard must still refuse before any network I/O.
        LlmClient client = LlmClients.createForTest(new TenantLlmSettings(
                "openai", "gpt-4o", "", "sk-test", null, null, null, false, "", "", "", ""));
        LlmException ex = assertThrows(LlmException.class,
                () -> client.classifyIntent("hello", new JSONObject()));
        assertTrue(ex.getMessage().contains("consent")
                ||  ex.getMessage().contains("LlmBaseExternalLlmAllowed"), ex.getMessage());
    }
}
