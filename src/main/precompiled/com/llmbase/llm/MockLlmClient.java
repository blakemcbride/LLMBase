package com.llmbase.llm;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.kissweb.json.JSONObject;

/**
 * The deterministic LLM used by all tests and by offline development (provider
 * <code>mock</code>).  Two layers:
 * <ol>
 *   <li><b>Fixtures</b> — a test registers exact responses keyed by operation and an
 *       input substring; the first match wins.</li>
 *   <li><b>Deterministic defaults</b> — simple rule-based behavior so the application is
 *       usable with no LLM at all (rule 8: useful when the LLM is unavailable).</li>
 * </ol>
 * No network, no randomness, no model.
 */
public class MockLlmClient implements LlmClient {

    private static final class Fixture {
        final String operation;
        final String inputContains;   // null = match any
        final JSONObject response;
        final boolean once;
        volatile boolean used;

        Fixture(String operation, String inputContains, JSONObject response, boolean once) {
            this.operation = operation;
            this.inputContains = inputContains;
            this.response = response;
            this.once = once;
        }
    }

    private static final List<Fixture> fixtures = new CopyOnWriteArrayList<>();

    /**
     * Register a canned response for an operation; <code>inputContains</code> (case-
     * insensitive substring of the operation's primary input) narrows the match, null
     * matches any input.  First registered match wins.
     */
    public static void register(String operation, String inputContains, JSONObject response) {
        fixtures.add(new Fixture(operation,
                inputContains == null ? null : inputContains.toLowerCase(), response, false));
    }

    /**
     * Like {@link #register}, but consumed by its first match — for testing
     * retry paths (first answer bad, second answer good).
     */
    public static void registerOnce(String operation, String inputContains, JSONObject response) {
        fixtures.add(new Fixture(operation,
                inputContains == null ? null : inputContains.toLowerCase(), response, true));
    }

    /** Remove all registered fixtures (test hygiene). */
    public static void clearFixtures() {
        fixtures.clear();
    }

    private static JSONObject fixtureFor(String operation, String input) {
        String lower = input == null ? "" : input.toLowerCase();
        for (Fixture f : fixtures) {
            if (f.used  ||  !f.operation.equals(operation)
                    ||  (f.inputContains != null  &&  !lower.contains(f.inputContains)))
                continue;
            if (f.once)
                f.used = true;
            return f.response;
        }
        return null;
    }

    @Override
    public JSONObject classifyIntent(String userMessage, JSONObject context) {
        JSONObject fixture = fixtureFor("classifyIntent", userMessage);
        if (fixture != null)
            return fixture;
        String m = userMessage == null ? "" : userMessage.toLowerCase();
        String intent;
        //  Memory statements ("My name is Blake", "Remember that our fiscal year is
        //  ...") parse deterministically; anchored at the start, so questions never
        //  match.
        JSONObject memory = com.llmbase.memory.MemoryService.parseStatement(userMessage);
        //  Self-referential/definitional questions first (question-gated, so action
        //  phrasings never reach it): the system must understand itself.
        if (com.llmbase.agent.SystemKnowledge.isSystemQuestion(userMessage))
            intent = "system_question";
        else if (com.llmbase.data.MockDataPlanner.matches(userMessage))
            //  Data-shaped ("Add a X named Y", "List the Xs"): the orchestrator
            //  resolves it against the catalog and falls back gracefully when
            //  nothing matches.
            intent = "data_action";
        else if (memory != null) {
            JSONObject out = new JSONObject();
            out.put("intent", "remember");
            out.put("confidence", 1.0);
            out.put("scope", memory.getString("scope"));
            out.put("key", memory.getString("key"));
            out.put("value", memory.getString("value"));
            return out;
        }
        else if (m.contains("?")  ||  m.startsWith("what")  ||  m.startsWith("who")  ||  m.startsWith("when")
                ||  m.startsWith("where")  ||  m.startsWith("why")  ||  m.startsWith("how")
                ||  m.startsWith("show")  ||  m.startsWith("list")  ||  m.startsWith("summarize"))
            intent = "question";
        else
            intent = "unknown";
        JSONObject out = new JSONObject();
        out.put("intent", intent);
        out.put("confidence", 1.0);
        return out;
    }

    @Override
    public JSONObject compileBuildOps(String instruction, JSONObject catalogContext) {
        JSONObject fixture = fixtureFor("compileBuildOps", instruction);
        if (fixture != null)
            return fixture;
        return com.llmbase.builder.MockBuildCompiler.compile(instruction, catalogContext);
    }

    @Override
    public JSONObject planDataAction(String message, JSONObject catalogContext) {
        JSONObject fixture = fixtureFor("planDataAction", message);
        if (fixture != null)
            return fixture;
        return com.llmbase.data.MockDataPlanner.plan(message, catalogContext);
    }

    @Override
    public String renderUserAnswer(JSONObject agentResult) {
        JSONObject fixture = fixtureFor("renderUserAnswer", agentResult == null ? null : agentResult.toString());
        if (fixture != null)
            return fixture.getString("answer");
        if (agentResult != null  &&  agentResult.has("answer"))
            return agentResult.getString("answer");
        return "Done.";
    }

    @Override
    public String getProviderName() {
        return "mock";
    }

    @Override
    public boolean isLocal() {
        return true;
    }
}
