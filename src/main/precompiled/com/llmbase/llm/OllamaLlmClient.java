package com.llmbase.llm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.kissweb.llm.Ollama;

/**
 * LLM client backed by an Ollama server, through the framework's
 * {@link org.kissweb.llm.Ollama} chat API (correct per-model chat templating with
 * explicit system/user roles).  Server URL, model, and timeout come from the tenant's
 * LLM settings.
 */
public class OllamaLlmClient extends AbstractLlmClient {

    public OllamaLlmClient(TenantLlmSettings settings) {
        super(settings);
    }

    @Override
    protected String rawComplete(String systemPrompt, String userPrompt) throws Exception {
        Ollama ollama = settings.getServerUrl().isEmpty() ? new Ollama()
                : new Ollama(settings.getServerUrl());
        String model = settings.getModel();
        ollama.setTimeoutSeconds(settings.getTimeoutSeconds());
        if (model != null  &&  !model.isEmpty())
            ollama.selectModel(model);
        List<Map<String, String>> messages = new ArrayList<>();
        Map<String, String> sys = new HashMap<>();
        sys.put("role", "system");
        sys.put("content", systemPrompt);
        messages.add(sys);
        Map<String, String> user = new HashMap<>();
        user.put("role", "user");
        user.put("content", userPrompt);
        messages.add(user);
        return ollama.chat(messages);
    }

    @Override
    public String getProviderName() {
        return "ollama";
    }

    @Override
    public boolean isLocal() {
        return true;
    }
}
