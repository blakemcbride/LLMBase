package com.llmbase.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.retrieval.WorkingContext;

/**
 * The agent's built-in self-model: what this system is, what its core concepts mean,
 * and what the assistant can do.  Questions about the system itself ("What is this
 * system?", "What is a memory?", "What can you do?") are answered from here — never
 * from tenant records — so they work with no matching data and with no LLM at all
 * (the graceful-degradation rule).  The capabilities answer is derived live from the
 * caller's permission-filtered tool catalog, so it describes what THIS user can
 * actually do rather than a wish list.
 * <br><br>
 * M2 state: this is the near-empty kernel's self-description; the builder phases
 * (LLMBase-Spec.md M5+) replace it with the full Build/Use model.
 */
public final class SystemKnowledge {

    private SystemKnowledge() {}

    // ------------------------------------------------------------------- topics

    private static final class Topic {
        final String name;
        final String definition;
        final String aliasAlt;   // the topic's aliases as one regex alternation
        final Pattern mention;   // those aliases as whole words

        Topic(String name, String definition, String... aliases) {
            this.name = name;
            this.definition = definition;
            this.aliasAlt = String.join("|", aliases);
            this.mention = Pattern.compile("\\b(?:" + aliasAlt + ")\\b", Pattern.CASE_INSENSITIVE);
        }
    }

    private static final String OVERVIEW =
            "This is an LLM-native business system kernel. It starts nearly empty by design — " +
            "a language model, an embeddings model, a PostgreSQL database, chat with persistent " +
            "conversations, remembered information (memories), users, roles, and auditing. The " +
            "application itself — its records, screens, and buttons — is BUILT by instruction: " +
            "an administrator switches chat to Build mode and describes what to store and how to " +
            "work with it (\"I have employees; I keep their name and start date\"), the system " +
            "shows the plan, and on confirmation constructs the tables, forms, and navigation. " +
            "Every applied instruction is saved and replayable, so the whole application can be " +
            "rebuilt from its build history. Deterministic, auditable code — never the AI — " +
            "executes every change.";

    private static final Topic[] TOPICS = {
        new Topic("memory",
            "A memory is generic information the agent retains, in two scopes: user (\"My " +
            "name is Blake\" — visible only to you) and tenant (\"Our fiscal year is February " +
            "to January\" — shared by everyone in your organization; storing one requires the " +
            "write permission). Say it in chat to remember it; view, edit, or forget memories " +
            "on the Memories screen.",
            "memor(?:y|ies)"),
        new Topic("build mode",
            "Build mode is the chat switch (administrators only) that changes what this " +
            "application IS. In Build mode your instruction is compiled into build operations, " +
            "the plan is shown — nothing happens until you press Apply, and operations that " +
            "destroy data additionally require typing the name of what would be destroyed. " +
            "Every applied instruction is recorded in the build log with both your words and " +
            "the exact operations.",
            "build mode", "builder", "build instructions?"),
        new Topic("entity",
            "An entity is one kind of record your application stores — employees, projects, " +
            "vendors — created by describing it in Build mode. Each entity gets its own " +
            "database table and typed fields; a field can be required, and a sensitive text " +
            "field can be stored encrypted.",
            "entit(?:y|ies)"),
        new Topic("field",
            "A field is one typed value on an entity. Types: text, longtext, integer, money, " +
            "decimal, date, time, datetime, boolean, lookup (a fixed choice list), and " +
            "reference (a link to another entity). Text fields can be marked encrypted — the " +
            "value is stored unreadable and only decrypted for authorized screens.",
            "fields?"),
        new Topic("form",
            "A form is a generic input screen over one entity — a list plus an editor — " +
            "created and reordered by instruction, with an optional navigation button. No " +
            "per-screen code exists: forms render from the application catalog.",
            "forms?"),
        new Topic("relationship",
            "A relationship connects two entities many-to-many (\"I assign employees to " +
            "projects\") through an automatically managed assignment table; the form offers " +
            "an Assign button. A many-to-one link is instead a reference field.",
            "relationships?", "assignments?"),
        new Topic("build script",
            "Every applied build instruction is saved — your words and the compiled " +
            "operations. That build log can be exported as a build script and replayed into " +
            "a fresh workspace to reproduce the application exactly.",
            "build scripts?", "build logs?", "replay(?:ing|ed)?"),
        new Topic("tenant",
            "A tenant is one company's isolated workspace with its own users, memories, " +
            "built application, and settings — including its own LLM providers (chat and " +
            "embeddings). You log in with the tenant's short name plus your username and " +
            "password.",
            "tenants?"),
        new Topic("permission",
            "Every action is gated by permissions granted through roles such as tenant_admin, " +
            "staff, and readonly. The server enforces permissions on every call, the agent's " +
            "tools re-check them, and denials are audited.",
            "permissions?", "roles?"),
        new Topic("audit",
            "Every consequential action, permission denial, settings change, and build " +
            "instruction is written to a per-tenant audit trail that administrators can review " +
            "on the Audit screen.",
            "audit(?:ing| trail)?"),
    };

    // ---------------------------------------------------------------- detection

    private static final String ALIAS_ALT = buildAliasAlt();

    private static String buildAliasAlt() {
        List<String> all = new ArrayList<>();
        for (Topic t : TOPICS)
            all.add(t.aliasAlt);
        return String.join("|", all);
    }

    /** Definitional shapes: "what is a memory", "define tenant", "how do permissions work", ... */
    private static final Pattern DEFINITIONAL = Pattern.compile(
            "\\b(?:what\\s+(?:is|are)|what's|define|explain)\\s+(?:a\\s+|an\\s+|the\\s+)?(?:" + ALIAS_ALT + ")\\b" +
            "|\\bwhat\\s+does\\s+(?:a\\s+|an\\s+|the\\s+)?(?:" + ALIAS_ALT + ")\\s+mean\\b" +
            "|\\bhow\\s+do(?:es)?\\s+(?:a\\s+|an\\s+|the\\s+)?(?:" + ALIAS_ALT + ")\\s+work\\b");

    private static boolean questionShaped(String m) {
        if (m.contains("?"))
            return true;
        for (String w : new String[]{"what", "who", "how", "why", "where", "when", "can ",
                "does ", "do ", "is ", "are ", "define", "explain", "help", "tell me"})
            if (m.startsWith(w))
                return true;
        return false;
    }

    private static boolean overviewShaped(String m) {
        for (String s : new String[]{"this system", "the system", "llmbase", "llm base",
                "who are you", "what are you", "what is this", "about this system",
                "what kind of system", "what system"})
            if (m.contains(s))
                return true;
        return false;
    }

    private static boolean capabilityShaped(String m) {
        for (String s : new String[]{"what can you", "what do you do", "what do you know",
                "capabilit", "what tools", "which tools", "how do i",
                "business function", "what functions", "what modules",
                "what does it do", "what does it support", "what does this system do",
                "what can it do"})
            if (m.contains(s))
                return true;
        return m.equals("help") || m.equals("help?") || m.startsWith("help me");
    }

    /**
     * True when the message asks about the system itself rather than about stored
     * data: self-referential ("this system", "what can you do") or definitional
     * about a known concept ("what is a memory?").  Used by the mock classifier and
     * as the orchestrator's fallback.
     */
    public static boolean isSystemQuestion(String message) {
        if (message == null)
            return false;
        String m = message.toLowerCase().trim();
        if (!questionShaped(m))
            return false;
        return overviewShaped(m) || capabilityShaped(m) || DEFINITIONAL.matcher(m).find();
    }

    // ------------------------------------------------------------------ answers

    /**
     * Answer a question about the system from the self-model, with no conversation
     * history (every answered topic is treated as new).
     */
    public static JSONObject answer(String message, WorkingContext ctx) {
        return answer(message, ctx, java.util.Collections.emptySet());
    }

    /**
     * Answer a question about the system from the self-model.  Returns
     * <code>{"answer": string, "topics": [string]}</code>; topics name the pieces of
     * built-in documentation used (the response's evidence).
     * <br><br>
     * <code>deliveredTopics</code> names the topics already delivered earlier in this
     * conversation (see {@link ConversationService#deliveredTopics}).  It only
     * affects the nothing-matched fallback: an explicit ask ("What is this
     * system?") is always answered, but the fallback does not re-introduce the
     * system with the overview it already gave.  History is an explicit parameter,
     * so this method stays deterministic — same inputs, same output.
     */
    public static JSONObject answer(String message, WorkingContext ctx,
                                    java.util.Set<String> deliveredTopics) {
        String m = message == null ? "" : message.toLowerCase().trim();
        StringBuilder text = new StringBuilder();
        JSONArray topics = new JSONArray();

        if (overviewShaped(m)) {
            text.append(OVERVIEW);
            topics.put("overview");
        }
        for (Topic t : TOPICS)
            if (t.mention.matcher(m).find()) {
                if (text.length() > 0)
                    text.append("\n\n");
                text.append(t.definition);
                topics.put(t.name);
            }
        if (capabilityShaped(m)) {
            if (text.length() > 0)
                text.append("\n\n");
            text.append(capabilities(ctx));
            topics.put("capabilities");
        }
        //  Routed here but nothing matched: the overview plus capabilities is the
        //  safe, always-true answer about the system — except that the overview is
        //  not repeated within one conversation (capabilities always answer, and
        //  they are caller-specific rather than boilerplate).
        if (text.length() == 0) {
            if (deliveredTopics == null  ||  !deliveredTopics.contains("overview")) {
                text.append(OVERVIEW).append("\n\n");
                topics.put("overview");
            }
            text.append(capabilities(ctx));
            topics.put("capabilities");
        }
        JSONObject out = new JSONObject();
        out.put("answer", text.toString());
        out.put("topics", topics);
        return out;
    }

    /**
     * What the assistant can do for THIS user, ending with the families of the
     * registered tools the caller's permissions actually allow.
     */
    private static String capabilities(WorkingContext ctx) {
        StringBuilder s = new StringBuilder(
                "I can answer questions about this system, remember information you tell me " +
                "(\"My name is Blake\" — just for you; \"Our fiscal year is February to " +
                "January\" — for your whole organization), and answer questions from what I " +
                "have remembered. Administrators can switch chat to Build mode to change the " +
                "application itself: describe the records to store (with encrypted fields " +
                "where needed), the forms, buttons, and assignments — I show the plan, apply " +
                "it on confirmation, and save every instruction for replay.");
        JSONArray tools = ctx == null ? null : ctx.getAvailableTools();
        if (tools != null  &&  tools.length() > 0) {
            TreeSet<String> families = new TreeSet<>();
            for (int i = 0; i < tools.length(); i++) {
                String name = tools.getJSONObject(i).getString("name", "");
                int dot = name.indexOf('.');
                if (dot > 0)
                    families.add(name.substring(0, dot));
            }
            if (!families.isEmpty())
                s.append(" The registered tools available to you cover: ")
                        .append(String.join(", ", families))
                        .append(" (").append(tools.length()).append(" tool(s) in all).");
        }
        return s.toString();
    }
}
