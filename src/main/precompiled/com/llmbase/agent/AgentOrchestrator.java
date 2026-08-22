package com.llmbase.agent;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.llm.LlmClient;
import com.llmbase.llm.LlmClients;
import com.llmbase.llm.LlmException;
import com.llmbase.retrieval.RetrievalService;
import com.llmbase.retrieval.WorkingContext;
import com.llmbase.security.Actor;
import com.llmbase.tool.ToolContext;
import com.llmbase.tool.ToolRegistry;
import com.llmbase.tool.ToolResult;

/**
 * The kernel's conversational agent.  Flow: resolve the conversation → retrieve
 * context (memories + recent turns) → classify intent → answer questions grounded in
 * remembered information or the built-in self-model, or store memories through the
 * registered tool → record turns → return a structured response (answer, evidence,
 * assumptions, missing information, conversation id).
 * <br><br>
 * The chat is NOT stateless: every dialogue persists as an
 * <code>llm_conversation</code> with append-only turns ({@link ConversationService}),
 * and the recent turns ride into the working context so the classifier can resolve
 * references across turns.  State stays explicit (parameters and rows) — the
 * pipeline itself remains deterministic.
 * <br><br>
 * The LLM proposes; deterministic code disposes: every action goes through the
 * {@link ToolRegistry} (validated, permission-checked, recorded), answers are
 * composed from retrieved records, and anything the agent cannot ground becomes
 * <i>missing information</i> — never a guess.  Later phases add the builder
 * conversation (Build mode — see LLMBase-Spec.md).
 */
public class AgentOrchestrator {

    /** The intents with built-in handlers (the classifier's documented vocabulary). */
    private static final java.util.Set<String> KNOWN_INTENTS = java.util.Set.of(
            "question", "system_question", "remember", "data_action");

    /**
     * Handle one user message outside any prior conversation (a new conversation is
     * started for it).  See {@link #handleUserMessage(Connection, Actor, String, Long)}.
     */
    public static JSONObject handleUserMessage(Connection db, Actor actor, String message)
            throws Exception {
        return handleUserMessage(db, actor, message, null);
    }

    /**
     * Handle one user message, optionally continuing a conversation (null, unknown,
     * or not-owned ids start a new one).  Returns the structured agent response; its
     * <code>conversation_id</code> is what the client sends back with the next message.
     */
    public static JSONObject handleUserMessage(Connection db, Actor actor, String message,
                                               Long conversationId) throws Exception {
        LlmClient llm = LlmClients.get();

        //  0. Resolve the persistent conversation this message continues.
        long convId = ConversationService.resolveOrStart(db, actor, conversationId);

        //  1-2. Retrieve grounding context (read permission enforced inside), plus
        //  the conversation's recent turns for cross-turn reference resolution.
        WorkingContext ctx = RetrievalService.assemble(db, actor, message);
        ctx.setConversationId(convId);
        ctx.setConversationTurns(ConversationService.recentTurns(db, convId));

        //  3. Classify intent (validated LLM output; mock is deterministic).
        JSONObject intent;
        try {
            intent = llm.classifyIntent(message, ctx.toJson());
        } catch (LlmException e) {
            intent = new JSONObject();
            intent.put("intent", "unknown");
        }
        String kind = intent.getString("intent", "unknown");

        //  Rule 8 (usable when the LLM is not): a label outside the built-in
        //  vocabulary — the provider is down, returned invalid output, said
        //  "unknown", or invented a name — is re-classified with the same
        //  deterministic ruleset the mock provider runs on, so explicit statements
        //  ("My name is ...") never degrade to a shrug.
        if (!KNOWN_INTENTS.contains(kind)) {
            JSONObject deterministic = new com.llmbase.llm.MockLlmClient().classifyIntent(message, null);
            if (!"unknown".equals(deterministic.getString("intent", "unknown"))) {
                intent = deterministic;
                kind = deterministic.getString("intent");
            }
        }

        //  The user's turn is part of the durable dialogue (with its classification).
        ConversationService.appendTurn(db, convId, "user", message, kind, null);

        JSONObject response;
        switch (kind) {
            case "remember":
                response = actRemember(db, actor, message, intent);
                break;
            case "data_action":
                //  A record request against the BUILT application; when nothing
                //  in the catalog matches, degrade to the ordinary question flow
                //  (the message may be about memories after all).
                response = actDataAction(db, actor, message, ctx);
                if (response == null)
                    response = answerQuestion(db, actor, message, ctx);
                break;
            case "question":
                response = answerQuestion(db, actor, message, ctx);
                break;
            case "system_question":
                response = answerSystemQuestion(db, message, ctx);
                break;
            default:
                //  Self-knowledge needs no LLM: even when the classifier is down
                //  (intent "unknown"), a question about the system is answerable.
                if (SystemKnowledge.isSystemQuestion(message))
                    response = answerSystemQuestion(db, message, ctx);
                else if (com.llmbase.builder.BuilderService.isBuildShaped(message)) {
                    //  The mode guard (LLMBase-Spec.md §6.6): a build-shaped
                    //  instruction in Use mode gets a pointer, never a guess.
                    response = base();
                    response.put("answer", "That sounds like a BUILD instruction — a change to what " +
                            "this application is.  Switch to Build mode (the checkbox above the " +
                            "message box) and say it again; I'll show you the plan before anything " +
                            "is applied.");
                } else {
                    response = base();
                    response.put("answer", "I'm not sure what you'd like me to do. You can ask me " +
                            "what this system is and what I can do, ask about information I have " +
                            "remembered, or tell me something to remember.");
                    response.getJSONArray("missing_information").put("A clearer statement of what you need");
                }
        }

        response.put("conversation_id", convId);

        //  The agent's turn completes the durable dialogue exchange.
        ConversationService.appendTurn(db, convId, "agent", response.getString("answer", ""), null, response);

        return response;
    }

    // ------------------------------------------------------------------ actions

    /**
     * "My name is Blake." / "Remember that our fiscal year is February to January."
     * Store remembered generic information through the memory.remember tool — scope
     * <code>user</code> (the logged-in user's own) or <code>tenant</code> (global to the
     * tenant).  Key/value come from the classifier when it supplies them, else from
     * the deterministic statement parse (so this works with no LLM at all).
     */
    private static JSONObject actRemember(Connection db, Actor actor, String message,
                                          JSONObject intent) {
        JSONObject response = base();
        String scope = intent.getString("scope", null);
        String key = intent.getString("key", null);
        String value = intent.getString("value", null);
        if (key == null  ||  value == null  ||  scope == null) {
            JSONObject parsed = com.llmbase.memory.MemoryService.parseStatement(message);
            if (parsed != null) {
                if (scope == null)
                    scope = parsed.getString("scope");
                if (key == null)
                    key = parsed.getString("key");
                if (value == null)
                    value = parsed.getString("value");
            }
        }
        if (key == null  ||  value == null) {
            response.put("answer", "What should I remember? State it like \"My favorite color is blue\" " +
                    "(just for you) or \"Our fiscal year is February to January\" (for everyone here).");
            response.getJSONArray("missing_information").put("What to remember (a key and a value)");
            return response;
        }
        if (scope == null)
            scope = "user";
        JSONObject args = new JSONObject();
        args.put("scope", scope);
        args.put("key", key);
        args.put("value", value);
        ToolResult r = ToolRegistry.invoke(new ToolContext(db, actor), "memory.remember", args);
        if (r.isOk()) {
            String forWhom = "user".equals(scope) ? "for you" : "for everyone in your organization";
            response.put("answer", "I'll remember that " + forWhom + ": "
                    + r.getData().getString("key").replace('_', ' ') + " — " + value + ".");
            addEvidence(response, "memory", r.getData().getLong("memoryId"), r.getData().getString("key"));
        } else {
            response.put("answer", "I could not remember that: " + r.getError());
            response.getJSONArray("missing_information").put(r.getError());
        }
        return response;
    }

    /**
     * A Use-mode data request against the BUILT application (LLMBase-Spec.md
     * M9): the LLM maps the message onto the catalog ({action, entity, values
     * | search}), and the catalog-generated <code>app.*</code> tools execute —
     * validated, permission-checked, recorded, audited, like every action.
     * Returns null when nothing in the catalog matches (the caller degrades to
     * the question flow).
     */
    private static JSONObject actDataAction(Connection db, Actor actor, String message,
                                            WorkingContext ctx) throws Exception {
        JSONObject application = ctx.getApplication();
        if (application.getJSONArray("entities", true).length() == 0)
            return null;
        JSONObject act;
        try {
            act = LlmClients.get().planDataAction(message, application);
        } catch (LlmException e) {
            //  Rule 8: the deterministic planner still works with no LLM.
            act = new com.llmbase.llm.MockLlmClient().planDataAction(message, application);
        }
        String action = act.getString("action", "none");
        String entityName = act.getString("entity", "");
        if (!"create".equals(action)  &&  !"list".equals(action)  &&  !"open".equals(action))
            return null;
        //  The entity (and its form, for navigation) from the catalog.
        com.llmbase.catalog.Catalog cat = com.llmbase.catalog.Catalog.get(db);
        com.llmbase.catalog.Catalog.Entity entity = cat.activeEntity(entityName);
        if (entity == null)
            return null;
        //  The named form when the user gave one, else the entity's first form.
        String formName = null;
        String requestedForm = act.getString("form", null);
        if (requestedForm != null) {
            com.llmbase.catalog.Catalog.Form form = cat.activeForm(requestedForm);
            if (form != null)
                formName = form.name;
        }
        if (formName == null)
            for (com.llmbase.catalog.Catalog.Form form : cat.forms.values())
                if (form.active  &&  form.entity.equals(entity.name)) {
                    formName = form.name;
                    break;
                }

        JSONObject response = base();
        if ("open".equals(action))
            return answerOpen(cat, entity, formName, response);
        if ("create".equals(action)) {
            ToolResult r = ToolRegistry.invoke(new ToolContext(db, actor),
                    "app." + entity.name + ".create", act.getJSONObject("values", true));
            if (r.isOk()) {
                long id = r.getData().getLong("id");
                response.put("answer", "Added " + entity.label + " \""
                        + r.getData().getString("label") + "\" (#" + id + ").");
                addRecordEvidence(response, entity.label, id, r.getData().getString("label"),
                        formName);
            } else {
                response.put("answer", "I could not add the " + entity.label + ": " + r.getError());
                response.getJSONArray("missing_information").put(r.getError());
            }
            return response;
        }
        //  list
        JSONObject args = new JSONObject();
        if (act.getString("search", null) != null)
            args.put("search", act.getString("search"));
        ToolResult r = ToolRegistry.invoke(new ToolContext(db, actor),
                "app." + entity.name + ".list", args);
        if (!r.isOk()) {
            response.put("answer", "I could not list " + entity.label + " records: " + r.getError());
            response.getJSONArray("missing_information").put(r.getError());
            return response;
        }
        JSONArray records = r.getData().getJSONArray("records", true);
        StringBuilder answer = new StringBuilder(records.length() + " " + entity.label
                + " record(s)");
        if (args.has("search"))
            answer.append(" matching \"").append(args.getString("search")).append('"');
        if (records.length() > 0) {
            answer.append(": ");
            for (int i = 0; i < Math.min(10, records.length()); i++) {
                if (i > 0)
                    answer.append(", ");
                answer.append(records.getJSONObject(i).getString("label"));
            }
            if (records.length() > 10)
                answer.append(", ...");
        }
        answer.append('.');
        response.put("answer", answer.toString());
        for (int i = 0; i < Math.min(10, records.length()); i++)
            addRecordEvidence(response, entity.label, records.getJSONObject(i).getLong("id"),
                    records.getJSONObject(i).getString("label"), formName);
        return response;
    }

    /**
     * "Edit employees" / "How do I get to the employee form?" — say exactly
     * how to reach the entity's screen, with a double-clickable evidence row
     * that opens it.  Deterministic; no LLM phrasing.
     */
    private static JSONObject answerOpen(com.llmbase.catalog.Catalog cat,
                                         com.llmbase.catalog.Catalog.Entity entity,
                                         String formName, JSONObject response) {
        if (formName == null) {
            response.put("answer", "There is no input form for " + entity.label + " yet.  "
                    + "In Build mode, say: \"I need an input form for "
                    + entity.label.toLowerCase() + "s. Add a button to get to the form.\"");
            response.getJSONArray("missing_information").put("A form for " + entity.label);
            return response;
        }
        com.llmbase.catalog.Catalog.Form form = cat.forms.get(formName);
        String navLabel = null;
        for (com.llmbase.catalog.Catalog.Nav nav : cat.nav)
            if (nav.form.equals(formName)) {
                navLabel = nav.label;
                break;
            }
        StringBuilder answer = new StringBuilder();
        if (navLabel != null)
            answer.append("Use the \"").append(navLabel)
                    .append("\" button on the left, or double-click the form row in the "
                            + "Evidence panel to open it now.");
        else
            answer.append("The \"").append(form.label).append("\" form exists but has no "
                    + "navigation button yet — double-click the form row in the Evidence "
                    + "panel to open it now, and in Build mode say \"Add a button to get "
                    + "to the ").append(form.label.toLowerCase()).append(" form\" to put "
                    + "it on the left.");
        response.put("answer", answer.toString());
        JSONObject e = new JSONObject();
        e.put("type", "form");
        e.put("id", 0);
        e.put("summary", "Open: " + form.label);
        e.put("form", formName);
        response.getJSONArray("evidence").put(e);
        return response;
    }

    /** Evidence for a BUILT-application record; carries its form for navigation. */
    private static void addRecordEvidence(JSONObject response, String entityLabel, long id,
                                          String label, String formName) {
        JSONObject e = new JSONObject();
        e.put("type", "record");
        e.put("id", id);
        e.put("summary", entityLabel + ": " + label);
        if (formName != null)
            e.put("form", formName);
        response.getJSONArray("evidence").put(e);
    }

    // ---------------------------------------------------------------- questions

    /**
     * A question about the system itself ("What is this system?", "What can you
     * do?") is answered from the built-in self-model ({@link SystemKnowledge}) —
     * never from tenant records, and never by echoing unrelated retrieval hits.
     * The conversation's already-delivered topics keep the fallback from
     * re-introducing the system mid-dialogue.
     */
    private static JSONObject answerSystemQuestion(Connection db, String message,
                                                   WorkingContext ctx) throws Exception {
        JSONObject response = base();
        java.util.Set<String> delivered = ctx.getConversationId() == null
                ? java.util.Collections.emptySet()
                : ConversationService.deliveredTopics(db, ctx.getConversationId());
        JSONObject knowledge = SystemKnowledge.answer(message, ctx, delivered);
        JSONArray topics = knowledge.getJSONArray("topics");
        for (int i = 0; i < topics.length(); i++)
            addEvidence(response, "system", 0, "Built-in system documentation: " + topics.getString(i));
        if (ctx.getConversationId() != null)
            ConversationService.addDeliveredTopics(db, ctx.getConversationId(), topics);
        //  Deliberately NOT polished through the LLM: the self-description is
        //  human-authored, authoritative prose — paraphrasing can only distort it.
        response.put("answer", knowledge.getString("answer"));
        return response;
    }

    private static JSONObject answerQuestion(Connection db, Actor actor, String message,
                                             WorkingContext ctx) throws Exception {
        //  A question retrieval cannot ground but the self-model can (a provider may
        //  classify "What is a memory?" as a plain question) is answered from the
        //  built-in system knowledge instead of echoing unrelated hits.
        if (SystemKnowledge.isSystemQuestion(message))
            return answerSystemQuestion(db, message, ctx);
        //  Likewise a provider may classify "Edit employees" as a plain question —
        //  the deterministic data-shape check rescues it before the memory flow
        //  answers "nothing remembered" (observed live, 2026-07-23).
        if (com.llmbase.data.MockDataPlanner.matches(message)) {
            JSONObject viaData = actDataAction(db, actor, message, ctx);
            if (viaData != null)
                return viaData;
        }
        JSONObject response = base();
        StringBuilder grounded = new StringBuilder();
        //  Remembered generic information first ("What is my name?").  A purely
        //  memory-grounded answer is returned as-is — deterministic and
        //  authoritative, like the self-model.
        JSONArray memoryHits = matchMemories(message, ctx);
        if (memoryHits.length() > 0) {
            StringBuilder recalled = new StringBuilder();
            for (int i = 0; i < memoryHits.length(); i++) {
                JSONObject mem = memoryHits.getJSONObject(i);
                String keyWords = mem.getString("key").replace('_', ' ');
                if (recalled.length() > 0)
                    recalled.append(" ");
                recalled.append("user".equals(mem.getString("scope")) ? "Your " : "Your organization's ")
                        .append(keyWords).append(" is ").append(mem.getString("value")).append(".");
                addEvidence(response, "memory", mem.getLong("id"), keyWords);
            }
            response.put("answer", recalled.toString());
            return response;
        }
        //  Semantically-recalled memories (marked retrieval=vector) answer paraphrase
        //  questions that share no words with the memory.  Similarity is not precise
        //  enough for the authoritative deterministic sentence above, so they ground
        //  the LLM-rendered draft instead.
        JSONArray semanticMems = semanticMemories(ctx, memoryHits);
        for (int i = 0; i < Math.min(3, semanticMems.length()); i++) {
            JSONObject mem = semanticMems.getJSONObject(i);
            String keyWords = mem.getString("key").replace('_', ' ');
            grounded.append("Remembered (")
                    .append("user".equals(mem.getString("scope")) ? "for you" : "organization-wide")
                    .append("): ").append(keyWords).append(" — ").append(mem.getString("value")).append(". ");
            addEvidence(response, "memory", mem.getLong("id"), keyWords);
        }
        if (grounded.length() == 0)
            grounded.append("I did not find any remembered information matching that.");
        //  Let the LLM polish the grounded answer (the mock passes it through).
        JSONObject draft = new JSONObject();
        draft.put("answer", grounded.toString());
        draft.put("question", message);
        String answer;
        try {
            answer = LlmClients.get().renderUserAnswer(draft);
        } catch (LlmException e) {
            answer = grounded.toString();
        }
        response.put("answer", answer);
        return response;
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The loaded memories recalled by vector similarity (marked
     * <code>retrieval: "vector"</code>) that the deterministic keyword matcher did
     * not already claim.
     */
    private static JSONArray semanticMemories(WorkingContext ctx, JSONArray alreadyMatched) {
        java.util.Set<Long> claimed = new java.util.HashSet<>();
        for (int i = 0; i < alreadyMatched.length(); i++)
            claimed.add(alreadyMatched.getJSONObject(i).getLong("id"));
        JSONArray out = new JSONArray();
        JSONArray memories = ctx.getMemories();
        for (int i = 0; i < memories.length(); i++) {
            JSONObject mem = memories.getJSONObject(i);
            if ("vector".equals(mem.getString("retrieval", ""))  &&  !claimed.contains(mem.getLong("id")))
                out.put(mem);
        }
        return out;
    }

    /**
     * The remembered items a question is about: a memory matches when any
     * significant word of the message equals a word of its key ("What is my
     * name?" → key <code>name</code>; "When does the fiscal year start?" → key
     * <code>fiscal_year</code>).  Deterministic — no LLM involved.
     */
    private static JSONArray matchMemories(String message, WorkingContext ctx) {
        JSONArray out = new JSONArray();
        java.util.List<String> keywords = RetrievalService.keywords(message);
        JSONArray memories = ctx.getMemories();
        for (int i = 0; i < memories.length(); i++) {
            JSONObject mem = memories.getJSONObject(i);
            for (String token : mem.getString("key", "").split("_"))
                if (token.length() >= 3  &&  keywords.contains(token)) {
                    out.put(mem);
                    break;
                }
        }
        return out;
    }

    private static JSONObject base() {
        JSONObject r = new JSONObject();
        r.put("answer", "");
        r.put("evidence", new JSONArray());
        r.put("assumptions", new JSONArray());
        r.put("missing_information", new JSONArray());
        r.put("recommended_actions", new JSONArray());
        return r;
    }

    private static void addEvidence(JSONObject response, String type, long id, String summary) {
        JSONObject e = new JSONObject();
        e.put("type", type);
        e.put("id", id);
        e.put("summary", summary == null ? "" : summary);
        response.getJSONArray("evidence").put(e);
    }
}
