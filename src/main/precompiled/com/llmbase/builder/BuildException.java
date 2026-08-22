package com.llmbase.builder;

import java.util.List;

/**
 * A build instruction was rejected.  Carries every problem found (the validator
 * reports the whole batch, not just the first issue), so the message can be
 * shown to the user — and, from M5 on, fed back to the LLM's validation retry.
 */
public class BuildException extends Exception {

    private final List<String> problems;

    public BuildException(String problem) {
        this(List.of(problem));
    }

    public BuildException(List<String> problems) {
        super(String.join("; ", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> getProblems() {
        return problems;
    }
}
