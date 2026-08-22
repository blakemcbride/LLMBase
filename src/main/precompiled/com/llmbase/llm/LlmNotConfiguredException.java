package com.llmbase.llm;

/**
 * The current tenant has not configured a (valid) LLM provider and
 * <code>LlmBaseTenantLlmRequired</code> is on.  A subclass of {@link LlmException} so
 * every existing graceful-degradation path (import summaries, screening-question
 * fallbacks, ...) handles it like any other LLM unavailability; interactive surfaces
 * (chat) catch it specifically and send the user to the LLM settings screen.
 */
public class LlmNotConfiguredException extends LlmException {

    public LlmNotConfiguredException(String message) {
        super(message);
    }
}
