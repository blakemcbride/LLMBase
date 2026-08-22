package com.llmbase.data;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

import com.llmbase.builder.Identifiers;
import com.llmbase.builder.MockBuildCompiler;

/**
 * The deterministic (mock) Use-mode data planner: a small anchored grammar
 * mapping "Add an employee named Jane" / "List the projects" onto the built
 * application's catalog — so conversational data entry works offline and every
 * test is reproducible.  Real providers plan through the full prompt; this is
 * the rule-8 fallback and the test harness.
 */
public final class MockDataPlanner {

    //  "Add a gadget named Widget One." / "Create new employee called Jane Roe"
    private static final Pattern CREATE = Pattern.compile(
            "^(?:add|create)\\s+(?:a\\s+|an\\s+|new\\s+)?(.+?)\\s+(?:named|called)\\s+(.+?)\\s*[.!]?\\s*$",
            Pattern.CASE_INSENSITIVE);
    //  "List the gadgets." / "Show employees containing smith"
    private static final Pattern LIST = Pattern.compile(
            "^(?:list|show)\\s+(?:all\\s+|the\\s+|my\\s+)?(.+?)"
            + "(?:\\s+(?:containing|matching)\\s+(.+?))?\\s*[.!?]?\\s*$",
            Pattern.CASE_INSENSITIVE);
    //  "Edit employees" / "Open the employee edit form"
    private static final Pattern OPEN = Pattern.compile(
            "^(?:open|edit)\\s+(?:the\\s+|my\\s+)?(.+?)"
            + "(?:\\s+(?:form|screen|records))?\\s*[.!?]?\\s*$",
            Pattern.CASE_INSENSITIVE);

    private MockDataPlanner() {}

    /** Syntactic pre-check (no catalog): could this be a data action? */
    public static boolean matches(String message) {
        if (message == null)
            return false;
        return CREATE.matcher(message.trim()).matches()
                ||  LIST.matcher(message.trim()).matches()
                ||  OPEN.matcher(message.trim()).matches();
    }

    /**
     * Plan against the catalog context ({entities: [{name, label,
     * labelField?, fields: [...]}]}).  Returns {action: none} when the message
     * does not resolve to a catalog entity.
     */
    public static JSONObject plan(String message, JSONObject catalogContext) {
        String m = message == null ? "" : message.trim();
        JSONObject none = new JSONObject().put("action", "none");
        if (catalogContext == null)
            return none;
        JSONArray entities = catalogContext.getJSONArray("entities", true);

        Matcher create = CREATE.matcher(m);
        if (create.matches()) {
            JSONObject entity = resolve(entities, create.group(1));
            if (entity == null  ||  entity.getString("labelField", null) == null)
                return none;
            JSONObject values = new JSONObject();
            values.put(entity.getString("labelField"), create.group(2).trim());
            return new JSONObject().put("action", "create")
                    .put("entity", entity.getString("name"))
                    .put("values", values);
        }

        Matcher list = LIST.matcher(m);
        if (list.matches()) {
            JSONObject entity = resolve(entities, list.group(1));
            if (entity == null)
                return none;
            JSONObject out = new JSONObject().put("action", "list")
                    .put("entity", entity.getString("name"));
            if (list.group(2) != null)
                out.put("search", list.group(2).trim());
            return out;
        }

        //  "Edit employees" / "Open the employee edit form": the phrase may
        //  name either a record type or a form.
        Matcher open = OPEN.matcher(m);
        if (open.matches()) {
            String phrase = open.group(1);
            JSONObject entity = resolve(entities, phrase);
            if (entity != null)
                return new JSONObject().put("action", "open")
                        .put("entity", entity.getString("name"));
            JSONObject form = resolveForm(catalogContext, phrase);
            if (form != null)
                return new JSONObject().put("action", "open")
                        .put("form", form.getString("name"))
                        .put("entity", form.getString("entity"));
        }
        return none;
    }

    /** Match a spoken phrase to a form by name or label. */
    private static JSONObject resolveForm(JSONObject catalogContext, String phrase) {
        String canonical = Identifiers.sanitize(phrase);
        JSONArray forms = catalogContext.getJSONArray("forms", true);
        for (int i = 0; i < forms.length(); i++) {
            JSONObject f = forms.getJSONObject(i);
            if (f.getString("name", "").equals(canonical)
                    ||  Identifiers.sanitize(f.getString("label", "")).equals(canonical))
                return f;
        }
        return null;
    }

    /** Match a spoken phrase ("the employees", "Gadget") to a catalog entity. */
    private static JSONObject resolve(JSONArray entities, String phrase) {
        String canonical = MockBuildCompiler.singular(Identifiers.sanitize(phrase));
        for (int i = 0; i < entities.length(); i++) {
            JSONObject e = entities.getJSONObject(i);
            String name = e.getString("name", "");
            String label = MockBuildCompiler.singular(
                    Identifiers.sanitize(e.getString("label", "")));
            if (name.equals(canonical)  ||  label.equals(canonical))
                return e;
        }
        return null;
    }
}
