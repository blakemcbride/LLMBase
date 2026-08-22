package com.llmbase.builder;

import org.kissweb.database.Connection;
import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.catalog.Catalog;
import com.llmbase.catalog.CatalogJson;
import com.llmbase.llm.LlmClients;
import com.llmbase.security.Actor;
import com.llmbase.security.Permissions;

/**
 * The Build-mode conversation's engine side (LLMBase-Spec.md §6.6): compile an
 * English instruction to build ops through the tenant's LLM, validate them
 * deterministically (feeding validation problems back for ONE compile retry),
 * and return the PLAN — summary, normalized ops, and which ops are
 * destructive — for the user to confirm.  Nothing is applied here; the
 * confirmed plan goes to {@link BuildEngine#applyInstruction}, which
 * re-validates against the then-current catalog.
 */
public final class BuilderService {

    /** Ops that destroy data and therefore require the stronger confirmation. */
    public static final java.util.Set<String> DESTRUCTIVE = java.util.Set.of(
            "drop_field_data", "drop_entity_data", "drop_relationship_data");

    private BuilderService() {}

    /**
     * Compile and validate one instruction.  Returns
     * <code>{summary, ops, destructive: [op labels]}</code>.
     * Throws {@link BuildException} when the LLM's ops fail validation even
     * after the feedback retry (the problems are the exception's payload),
     * and when the instruction compiles to nothing.
     */
    public static JSONObject propose(Connection db, Actor actor, String instruction)
            throws Exception {
        actor.require(db, Permissions.ADMIN);
        JSONObject catalogJson = CatalogJson.toJson(Catalog.get(db));
        //  The recent build history rides along so "it", "that form", and
        //  follow-up phrasings can resolve against what was just built.
        catalogJson.put("recentBuilds", db.fetchAllJSON(
                "select seq, instruction_text from app_build_log order by seq desc limit 10"));

        JSONObject compiled = LlmClients.get().compileBuildOps(instruction, catalogJson);
        JSONArray ops = compiled.getJSONArray("ops", true);
        if (ops.length() == 0)
            throw new BuildException("I could not turn that into build operations. "
                    + "Describe what to store or how the screens should change — for example: "
                    + "\"I have employees; I keep their name and start date.\"");

        try {
            OpValidator.validate(Catalog.get(db).copy(), ops);
        } catch (BuildException first) {
            //  One retry with the validator's findings fed back (the same
            //  pattern AbstractLlmClient applies to malformed JSON).
            JSONObject second = LlmClients.get().compileBuildOps(instruction
                    + "\n\nYour previous operations were rejected: " + first.getMessage()
                    + "\nCompile the instruction again, corrected.", catalogJson);
            ops = second.getJSONArray("ops", true);
            if (ops.length() == 0)
                throw first;
            OpValidator.validate(Catalog.get(db).copy(), ops);   // throws to the caller if still bad
            compiled = second;
        }

        //  The names of what would be destroyed — the UI requires the user to
        //  TYPE the first one back before a destructive plan may be applied.
        JSONArray destructive = new JSONArray();
        for (int i = 0; i < ops.length(); i++) {
            JSONObject op = ops.getJSONObject(i);
            if (!DESTRUCTIVE.contains(op.getString("op", "")))
                continue;
            String target = op.getString("field", null);
            if (target == null)
                target = op.getString("name", op.getString("entity", "?"));
            destructive.put(target);
        }

        JSONObject out = new JSONObject();
        out.put("summary", compiled.getString("summary", "Apply " + ops.length() + " operation(s)."));
        out.put("ops", ops);
        //  The deterministic per-op description: what the user reads is derived
        //  from the ops themselves, not from what the model says about them.
        out.put("plan", OpDescriber.describe(ops));
        out.put("destructive", destructive);
        return out;
    }

    /**
     * True when a Use-mode message reads like a build instruction — the mode
     * guard: the chat suggests switching to Build mode instead of guessing.
     */
    public static boolean isBuildShaped(String message) {
        return MockBuildCompiler.isBuildShaped(message);
    }
}
