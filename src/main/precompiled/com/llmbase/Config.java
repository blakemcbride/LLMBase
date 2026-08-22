package com.llmbase;

import java.util.function.Function;

import org.kissweb.restServer.MainServlet;

/**
 * Typed access to the LLMBase configuration keys in <code>application.ini</code> ([main] section).
 * <br><br>
 * All keys are optional; every getter falls back to a safe default when the key is absent,
 * empty, or unparseable.  The production instance reads through
 * {@link MainServlet#getEnvironment(String)}; tests construct an instance with their own
 * lookup function so no running server is needed.
 * <br><br>
 * Remember that empty values in <code>application.ini</code> must be written
 * <code>Key = ""</code> (a bare <code>Key =</code> parses to null and breaks startup).
 */
public final class Config {

    private static Config instance;

    private final Function<String, String> lookup;

    /**
     * Create a Config backed by an arbitrary key lookup (used by tests).
     *
     * @param lookup returns the raw string value for a key, or null when absent
     */
    public Config(Function<String, String> lookup) {
        this.lookup = lookup;
    }

    /**
     * The production instance, backed by <code>application.ini</code> via
     * {@link MainServlet#getEnvironment(String)}.
     */
    public static synchronized Config get() {
        if (instance == null)
            instance = new Config(key -> {
                Object val = MainServlet.getEnvironment(key);
                return val == null ? null : val.toString();
            });
        return instance;
    }

    /**
     * Replace the singleton (tests that need specific keys, e.g. the field
     * encryption key).  Pass null to restore the application.ini-backed
     * instance on next {@link #get()}.
     */
    public static synchronized void setInstance(Config c) {
        instance = c;
    }

    /** LLM request timeout in seconds.  Default 120. */
    public int getTimeoutSeconds() {
        return intValue("LlmBaseTimeoutSeconds", 120);
    }

    /** Maximum tokens per LLM response.  Default 2048. */
    public int getMaxTokens() {
        return intValue("LlmBaseMaxTokens", 2048);
    }

    /** LLM sampling temperature.  Default 0.2. */
    public double getTemperature() {
        return doubleValue("LlmBaseTemperature", 0.2);
    }

    /**
     * Whether vector (embedding) retrieval is enabled system-wide.  Embeddings are
     * stored in PostgreSQL (pgvector) inside each tenant schema; a tenant
     * participates once it also configures an embeddings provider on the LLM
     * Settings screen.  Default false.
     */
    public boolean isVectorEnabled() {
        return boolValue("LlmBaseVectorEnabled", false);
    }

    /**
     * The installation-wide key encrypting dynamic fields flagged
     * <code>encrypted</code> (LLMBase-Spec.md D-M5): a Base64 256-bit key from
     * <code>Crypto.generateKeyBase64()</code>, or any passphrase.  Default empty
     * (not configured — defining or using encrypted fields then fails loudly).
     */
    public String getEncryptionKey() {
        return stringValue("LlmBaseEncryptionKey", "");
    }

    /** Prompt logging level: off | metadata | full.  Default metadata. */
    public String getPromptLogging() {
        return stringValue("LlmBasePromptLogging", "metadata").toLowerCase();
    }

    /** Whether business data may be sent to non-local (cloud) LLM providers.  Default false. */
    public boolean isExternalLlmAllowed() {
        return boolValue("LlmBaseExternalLlmAllowed", false);
    }

    /** Whether the dev tenants (admin/demo with a kiss user) are seeded at startup.  Default false; must be off in production. */
    public boolean isSeedDevTenants() {
        return boolValue("LlmBaseSeedDevTenants", false);
    }

    /** Login name of the initial administration-tenant user, created on first startup.  Default "admin". */
    public String getAdminUser() {
        return stringValue("LlmBaseAdminUser", "admin").trim().toLowerCase();
    }

    /** Password for the initial administration-tenant user.  Default empty (no login created until set). */
    public String getAdminPassword() {
        return stringValue("LlmBaseAdminPassword", "");
    }

    private String raw(String key) {
        String val = lookup.apply(key);
        if (val == null)
            return null;
        val = val.trim();
        return val.isEmpty() ? null : val;
    }

    private String stringValue(String key, String def) {
        String val = raw(key);
        return val == null ? def : val;
    }

    private boolean boolValue(String key, boolean def) {
        String val = raw(key);
        if (val == null)
            return def;
        switch (val.toLowerCase()) {
            case "true":
            case "yes":
            case "y":
            case "1":
                return true;
            case "false":
            case "no":
            case "n":
            case "0":
                return false;
            default:
                return def;
        }
    }

    private int intValue(String key, int def) {
        String val = raw(key);
        if (val == null)
            return def;
        try {
            return Integer.parseInt(val);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private double doubleValue(String key, double def) {
        String val = raw(key);
        if (val == null)
            return def;
        try {
            return Double.parseDouble(val);
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
