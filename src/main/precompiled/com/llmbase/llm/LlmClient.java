package com.llmbase.llm;

import org.kissweb.json.JSONObject;

/**
 * The LLM operations the kernel uses.  Every structured result is validated before it
 * is returned — callers never see malformed output.  All access to language models
 * goes through this interface; kernel code never talks to a provider class directly,
 * and the provider is selected per tenant ({@link LlmClients#get()}).
 * <br><br>
 * The LLM proposes; deterministic code disposes: nothing returned here is authoritative
 * until verified or committed through a deterministic tool.  Later phases add the
 * builder operation (compileBuildOps — see LLMBase-Spec.md).
 */
public interface LlmClient {

    /**
     * Classify a user message.  Returns at least
     * <code>{intent, confidence}</code> where intent is one of:
     * question, system_question, remember, unknown.
     */
    JSONObject classifyIntent(String userMessage, JSONObject context) throws LlmException;

    /**
     * Compile a Build-mode instruction into build ops (LLMBase-Spec.md §6.6).
     * <code>catalogContext</code> is the current application catalog
     * (CatalogJson.toJson).  Returns <code>{summary, ops: [...]}</code>; the ops
     * are PROPOSALS — the deterministic validator and engine decide what is
     * actually applied.
     */
    JSONObject compileBuildOps(String instruction, JSONObject catalogContext) throws LlmException;

    /**
     * Plan a Use-mode DATA action against the built application
     * (LLMBase-Spec.md M9): map "Add an employee named Jane" onto the catalog.
     * Returns <code>{action: create|list|none, entity?, values?, search?}</code> —
     * a PROPOSAL; the catalog-generated tools validate and execute.
     */
    JSONObject planDataAction(String message, JSONObject catalogContext) throws LlmException;

    /**
     * Render the final user-facing answer text from a structured agent result.
     */
    String renderUserAnswer(JSONObject agentResult) throws LlmException;

    /** Provider name for logs and the health endpoint. */
    String getProviderName();

    /**
     * True when the model runs locally (mock, Ollama).  Business text must not be sent
     * to a non-local provider unless the tenant consented (or
     * <code>LlmBaseExternalLlmAllowed</code>).
     */
    boolean isLocal();
}
