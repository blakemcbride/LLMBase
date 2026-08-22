package com.llmbase.llm;

import org.kissweb.llm.OpenRouter;

/**
 * LLM client backed by OpenRouter (a gateway to many hosted models), through the
 * framework's {@link org.kissweb.llm.OpenRouter} class.  API key and model (an
 * OpenRouter model id such as <code>anthropic/claude-sonnet-4.5</code>) come from the
 * tenant's LLM settings; the operation's system prompt is prepended to the user prompt
 * (the framework class owns the request envelope).  Non-local: business text is sent
 * only with the tenant's recorded consent (see
 * {@link AbstractLlmClient#externalAllowed}).
 */
public class OpenRouterLlmClient extends AbstractLlmClient {

    public OpenRouterLlmClient(TenantLlmSettings settings) {
        super(settings);
    }

    @Override
    protected String rawComplete(String systemPrompt, String userPrompt) throws Exception {
        OpenRouter ai = new OpenRouter(settings.getApiKey(), settings.getModel());
        ai.setTemperature((float) settings.getTemperature());
        return ai.send(systemPrompt + "\n\n" + userPrompt);
    }

    @Override
    public String getProviderName() {
        return "openrouter";
    }

    @Override
    public boolean isLocal() {
        return false;
    }
}
