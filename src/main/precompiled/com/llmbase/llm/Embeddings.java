package com.llmbase.llm;

import org.kissweb.llm.Ollama;
import org.kissweb.llm.OpenAI;

/**
 * Embedding computation with a tenant's configured embeddings provider (the
 * <code>embedding*</code> fields of {@link TenantLlmSettings}) — independent of the
 * chat provider, so a tenant can chat through one provider while embedding with
 * another.  Used by the settings screen's Test Embeddings button, and by vector
 * indexing and search.  The <code>mock</code> provider produces deterministic
 * pseudo-embeddings (no server, no semantic meaning) for offline development and
 * tests, mirroring the mock chat provider.
 */
public final class Embeddings {

    private Embeddings() {}

    /**
     * Embed one text with the tenant's configured embeddings provider.
     *
     * @return the embedding vector (never empty)
     * @throws LlmException when no embeddings provider is configured, the provider is
     *         unreachable, or it returns no embedding
     */
    public static double[] embed(TenantLlmSettings s, String text) throws LlmException {
        String provider = s.getEmbeddingProvider();
        try {
            switch (provider) {
                case "mock":
                    return mockEmbedding(text);
                case "ollama": {
                    Ollama ollama = s.getEmbeddingUrl().isEmpty() ? new Ollama()
                            : new Ollama(s.getEmbeddingUrl());
                    if (!ollama.isOllamaUp())
                        throw new LlmException("The Ollama server "
                                + (s.getEmbeddingUrl().isEmpty() ? "(default local)" : "at " + s.getEmbeddingUrl())
                                + " is not reachable");
                    double[] v = ollama.getEmbeddings(s.getEmbeddingModel(), text);
                    if (v.length == 0)
                        throw new LlmException("The Ollama server returned no embedding — is model '"
                                + s.getEmbeddingModel() + "' pulled and embedding-capable?");
                    return v;
                }
                case "openai": {
                    OpenAI ai = new OpenAI(s.getEmbeddingApiKey(), s.getEmbeddingModel(), false);
                    double[] v = ai.getEmbeddings(text);
                    if (v.length == 0)
                        throw new LlmException("OpenAI returned no embedding for model '"
                                + s.getEmbeddingModel() + "'");
                    return v;
                }
                case "":
                    throw new LlmException("No embeddings provider is configured");
                default:
                    throw new LlmException("Unknown embeddings provider '" + provider + "'");
            }
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException("Embeddings provider '" + provider + "' failed: " + e.getMessage(), e);
        }
    }

    /**
     * A deterministic pseudo-embedding: the same text always yields the same vector,
     * different texts (almost always) yield different ones.  Carries no semantic
     * similarity — offline development and tests only.
     */
    private static double[] mockEmbedding(String text) {
        long h = 1125899906842597L;
        for (int i = 0; i < text.length(); i++)
            h = 31 * h + text.charAt(i);
        java.util.Random rnd = new java.util.Random(h);
        double[] v = new double[8];
        for (int i = 0; i < v.length; i++)
            v[i] = rnd.nextDouble() * 2 - 1;
        return v;
    }
}
