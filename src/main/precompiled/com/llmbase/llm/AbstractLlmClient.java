package com.llmbase.llm;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.kissweb.json.JSONObject;

import com.llmbase.Config;
import com.llmbase.llm.LlmJsonValidator.FieldType;
import com.llmbase.llm.LlmJsonValidator.Spec;

/**
 * Base for real (completion-driven) LLM clients.  Implements the kernel's LLM
 * operations on top of one provider hook, {@link #rawComplete}, adding the pieces
 * every provider needs:
 * <ul>
 *   <li><b>validation with one retry</b> — malformed structured output is retried once
 *       with the validation errors fed back, then fails safe ({@link LlmException});</li>
 *   <li><b>the external-provider guard</b> — operations carrying business text refuse to
 *       run against a non-local provider unless <code>LlmBaseExternalLlmAllowed</code>;</li>
 *   <li><b>prompt logging</b> per <code>LlmBasePromptLogging</code> (off | metadata | full).</li>
 * </ul>
 */
public abstract class AbstractLlmClient implements LlmClient {

    private static final Logger logger = LogManager.getLogger("llmbase.llm");

    /** The owning tenant's settings; null for the global (application.ini) client. */
    protected final TenantLlmSettings settings;

    protected AbstractLlmClient() {
        this(null);
    }

    protected AbstractLlmClient(TenantLlmSettings settings) {
        this.settings = settings;
    }

    /**
     * Provider hook: complete a (system, user) prompt pair and return the raw model
     * output text.
     */
    protected abstract String rawComplete(String systemPrompt, String userPrompt) throws Exception;

    /**
     * Whether business text may be sent to this provider when it is non-local: the
     * tenant's own consent (LLM settings screen), or the installation-wide
     * <code>LlmBaseExternalLlmAllowed</code>.
     */
    protected boolean externalAllowed() {
        if (settings != null  &&  settings.isExternalAllowed())
            return true;
        return Config.get().isExternalLlmAllowed();
    }

    @Override
    public JSONObject classifyIntent(String userMessage, JSONObject context) throws LlmException {
        Spec spec = new Spec()
                .require("intent", FieldType.STRING)
                .allow("confidence", FieldType.NUMBER)
                .allow("scope", FieldType.STRING)
                .allow("key", FieldType.STRING)
                .allow("value", FieldType.STRING);
        return structured("classifyIntent", Prompts.classifyIntentSystem(),
                Prompts.classifyIntentUser(userMessage, context), spec, true);
    }

    @Override
    public JSONObject compileBuildOps(String instruction, JSONObject catalogContext) throws LlmException {
        Spec spec = new Spec()
                .require("ops", FieldType.ARRAY)
                .allow("summary", FieldType.STRING);
        return structured("compileBuildOps", Prompts.compileBuildOpsSystem(),
                Prompts.compileBuildOpsUser(instruction, catalogContext), spec, true);
    }

    @Override
    public JSONObject planDataAction(String message, JSONObject catalogContext) throws LlmException {
        Spec spec = new Spec()
                .require("action", FieldType.STRING)
                .allow("entity", FieldType.STRING)
                .allow("values", FieldType.OBJECT)
                .allow("search", FieldType.STRING);
        return structured("planDataAction", Prompts.planDataActionSystem(),
                Prompts.planDataActionUser(message, catalogContext), spec, true);
    }

    @Override
    public String renderUserAnswer(JSONObject agentResult) throws LlmException {
        Spec spec = new Spec().require("answer", FieldType.STRING);
        JSONObject out = structured("renderUserAnswer", Prompts.renderUserAnswerSystem(),
                Prompts.renderUserAnswerUser(agentResult), spec, true);
        return out.getString("answer");
    }

    /**
     * Run one structured operation: guard, complete, validate; on validation failure
     * retry once with the problems appended; then fail safe.
     */
    protected JSONObject structured(String operation, String systemPrompt, String userPrompt,
                                    Spec spec, boolean carriesBusinessData) throws LlmException {
        if (carriesBusinessData  &&  !isLocal()  &&  !externalAllowed())
            throw new LlmException("Refusing to send business data to non-local LLM provider '"
                    + getProviderName() + "' (requires the external-provider consent on the LLM"
                    + " Settings screen, or LlmBaseExternalLlmAllowed)");
        String feedback = null;
        LlmException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            String user = feedback == null ? userPrompt
                    : userPrompt + "\n\nYour previous answer was invalid: " + feedback +
                      "\nAnswer again with ONLY a valid JSON object.";
            long start = System.currentTimeMillis();
            String raw;
            try {
                raw = rawComplete(systemPrompt, user);
            } catch (Exception e) {
                throw new LlmException("LLM provider '" + getProviderName() + "' failed for "
                        + operation + ": " + e.getMessage(), e);
            }
            long ms = System.currentTimeMillis() - start;
            logCall(operation, systemPrompt, user, raw, ms, attempt);
            try {
                return LlmJsonValidator.parseAndValidate(raw, spec);
            } catch (LlmException e) {
                last = e;
                feedback = e.getMessage();
            }
        }
        throw new LlmException("LLM output for " + operation + " failed validation after retry: "
                + last.getMessage(), last);
    }

    private void logCall(String operation, String system, String user, String raw, long ms, int attempt) {
        String mode = Config.get().getPromptLogging();
        if ("off".equals(mode))
            return;
        logger.info("llm op=" + operation + " provider=" + getProviderName()
                + " attempt=" + attempt + " ms=" + ms
                + " promptChars=" + (system.length() + user.length())
                + " responseChars=" + (raw == null ? 0 : raw.length()));
        if ("full".equals(mode)) {
            logger.info("llm prompt [" + operation + "]:\n" + system + "\n---\n" + user);
            logger.info("llm response [" + operation + "]:\n" + raw);
        }
    }
}
