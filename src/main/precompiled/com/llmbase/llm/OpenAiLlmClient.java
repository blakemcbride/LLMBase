package com.llmbase.llm;

import org.kissweb.llm.OpenAI;

/**
 * LLM client backed by OpenAI, through the framework's {@link org.kissweb.llm.OpenAI}
 * class.  API key and model come from the tenant's LLM settings.  The framework class
 * supplies its own system message, so the operation's system prompt is prepended to the
 * user prompt (the prompts are self-contained instructions, so this preserves behavior).
 * Reasoning models (o-series, gpt-5 family) reject a temperature parameter; they are
 * recognized by name and constructed accordingly.  Models that OpenAI serves only through
 * its responses endpoint (the codex models, for example) need no configuration here — the
 * framework class detects that and switches endpoints itself.  Non-local: business text is
 * sent only with the tenant's recorded consent (see {@link AbstractLlmClient#externalAllowed}).
 */
public class OpenAiLlmClient extends AbstractLlmClient {

    public OpenAiLlmClient(TenantLlmSettings settings) {
        super(settings);
    }

    private static boolean isReasoningModel(String model) {
        return model.matches("^o[0-9].*")  ||  model.startsWith("gpt-5");
    }

    @Override
    protected String rawComplete(String systemPrompt, String userPrompt) throws Exception {
        String model = settings.getModel();
        boolean reasoning = isReasoningModel(model);
        OpenAI ai = new OpenAI(settings.getApiKey(), model, reasoning);
        if (!reasoning)
            ai.setTemperature((float) settings.getTemperature());
        return ai.send(systemPrompt + "\n\n" + userPrompt);
    }

    @Override
    public String getProviderName() {
        return "openai";
    }

    @Override
    public boolean isLocal() {
        return false;
    }
}
