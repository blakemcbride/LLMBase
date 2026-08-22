package com.llmbase.llm;

import org.kissweb.json.JSONObject;

import com.llmbase.obs.Metrics;

/**
 * Decorates any {@link LlmClient} with observability (Phase 21): every operation —
 * mock included — is timed and counted in {@link Metrics} by operation and provider,
 * with failures recorded.  Pure pass-through otherwise.
 */
public class MeteredLlmClient implements LlmClient {

    private final LlmClient delegate;

    public MeteredLlmClient(LlmClient delegate) {
        this.delegate = delegate;
    }

    private interface Op<T> {
        T run() throws LlmException;
    }

    private <T> T metered(String operation, Op<T> op) throws LlmException {
        long start = System.currentTimeMillis();
        try {
            T result = op.run();
            Metrics.recordLlm(operation, delegate.getProviderName(),
                    System.currentTimeMillis() - start, true, null);
            return result;
        } catch (LlmException e) {
            Metrics.recordLlm(operation, delegate.getProviderName(),
                    System.currentTimeMillis() - start, false, e.getMessage());
            throw e;
        }
    }

    @Override
    public JSONObject classifyIntent(String userMessage, JSONObject context) throws LlmException {
        return metered("classifyIntent", () -> delegate.classifyIntent(userMessage, context));
    }

    @Override
    public JSONObject compileBuildOps(String instruction, JSONObject catalogContext) throws LlmException {
        return metered("compileBuildOps", () -> delegate.compileBuildOps(instruction, catalogContext));
    }

    @Override
    public JSONObject planDataAction(String message, JSONObject catalogContext) throws LlmException {
        return metered("planDataAction", () -> delegate.planDataAction(message, catalogContext));
    }

    @Override
    public String renderUserAnswer(JSONObject agentResult) throws LlmException {
        return metered("renderUserAnswer", () -> delegate.renderUserAnswer(agentResult));
    }

    @Override
    public String getProviderName() {
        return delegate.getProviderName();
    }

    @Override
    public boolean isLocal() {
        return delegate.isLocal();
    }
}
