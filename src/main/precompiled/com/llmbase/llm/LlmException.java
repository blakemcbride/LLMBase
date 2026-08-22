package com.llmbase.llm;

/**
 * An LLM operation failed after all retries (unreachable provider, or output that
 * never validated).  Callers treat this as "the LLM could not help" and fall back to
 * a safe path — never as license to guess.
 */
public class LlmException extends Exception {

    public LlmException(String message) {
        super(message);
    }

    public LlmException(String message, Throwable cause) {
        super(message, cause);
    }
}
