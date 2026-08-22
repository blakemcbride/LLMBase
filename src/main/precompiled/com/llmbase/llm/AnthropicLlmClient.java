package com.llmbase.llm;

import org.kissweb.llm.Anthropic;

/**
 * LLM client backed by Anthropic (Claude), through the framework's
 * {@link org.kissweb.llm.Anthropic} class.  API key, model, max tokens, and temperature
 * come from the tenant's LLM settings; the operation's system prompt is prepended to the
 * user prompt (the framework class owns the request envelope).  Non-local: business text
 * is sent only with the tenant's recorded consent (see
 * {@link AbstractLlmClient#externalAllowed}).
 */
public class AnthropicLlmClient extends AbstractLlmClient {

    public AnthropicLlmClient(TenantLlmSettings settings) {
        super(settings);
    }

    @Override
    protected String rawComplete(String systemPrompt, String userPrompt) throws Exception {
        Anthropic ai = new Anthropic(settings.getApiKey(), settings.getModel());
        ai.setMaxTokens(settings.getMaxTokens());
        ai.setTemperature((float) settings.getTemperature());
        return ai.send(systemPrompt + "\n\n" + userPrompt);
    }

    @Override
    public String getProviderName() {
        return "anthropic";
    }

    @Override
    public boolean isLocal() {
        return false;
    }
}
