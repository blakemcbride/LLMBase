package com.llmbase.builder;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

/**
 * The deterministic (mock) build-instruction compiler: a small anchored
 * grammar covering the canonical narrative (LLMBase-Spec.md §1), so the whole
 * builder works offline and every test is reproducible with no LLM.  Real
 * providers compile through the full prompt instead; this is the rule-8
 * fallback and the test harness — NOT the product's language understanding.
 */
public final class MockBuildCompiler {

    private MockBuildCompiler() {}

    //  "I have employees ..." / "I want to track projects ..."
    private static final Pattern ENTITY = Pattern.compile(
            "\\bi\\s+(?:have|(?:want\\s+to\\s+|need\\s+to\\s+)?track)\\s+([a-z]+)",
            Pattern.CASE_INSENSITIVE);
    //  "... I keep their name, home address, and start date"
    private static final Pattern FIELDS = Pattern.compile(
            "\\bkeep(?:ing)?\\s+(?:their\\s+|a\\s+|an\\s+|its\\s+)?([^.!?]+)",
            Pattern.CASE_INSENSITIVE);
    //  "I also store the employee's social security number"
    private static final Pattern STORE = Pattern.compile(
            "\\bstore\\s+the\\s+([a-z_]+)'s\\s+([^.!?]+)",
            Pattern.CASE_INSENSITIVE);
    //  "I need an input form for these employees" / "a CRUD screen for clients"
    private static final Pattern FORM = Pattern.compile(
            "\\b(?:form|screen|page)\\s+for\\s+(?:these\\s+|the\\s+|my\\s+|all\\s+)?([a-z_]+)",
            Pattern.CASE_INSENSITIVE);
    //  "I like the fields in a different order: name, start date, ..."
    private static final Pattern REORDER = Pattern.compile(
            "\\border\\s*[:\\-]?\\s+([^.!?]+)",
            Pattern.CASE_INSENSITIVE);
    //  "I assign employees to projects."
    private static final Pattern ASSIGN = Pattern.compile(
            "\\bassign\\s+([a-z_]+)\\s+to\\s+([a-z_]+)",
            Pattern.CASE_INSENSITIVE);
    //  "I first select the client" / "select the client first" / "the client
    //  selection must be the first thing" — the screen's master selector.
    private static final Pattern SCOPE = Pattern.compile(
            "\\bfirst\\s+select\\s+(?:the\\s+|a\\s+)?([a-z_]+)"
            + "|\\bselect\\s+(?:the\\s+|a\\s+)?([a-z_]+)\\s+first"
            + "|\\b(?:the\\s+)?([a-z_]+)\\s+(?:selection|dropdown|drop-down)\\b[^.!?]*\\bfirst\\b",
            Pattern.CASE_INSENSITIVE);
    //  "On the projects screen, ..." — names the form the instruction is about.
    private static final Pattern ON_SCREEN = Pattern.compile(
            "\\b(?:on|for|in)\\s+the\\s+([a-z_]+)\\s+(?:screen|form|page)",
            Pattern.CASE_INSENSITIVE);

    /**
     * Compile one instruction against the catalog context.  Returns
     * <code>{summary, ops}</code>; unrecognized instructions return empty ops.
     */
    public static JSONObject compile(String instruction, JSONObject catalogContext) {
        String m = instruction == null ? "" : instruction;
        JSONArray ops = new JSONArray();

        Matcher assign = ASSIGN.matcher(m);
        Matcher store = STORE.matcher(m);
        Matcher form = FORM.matcher(m);
        Matcher reorder = REORDER.matcher(m);
        Matcher entity = ENTITY.matcher(m);

        if (assign.find()) {
            String from = singular(assign.group(1));
            String to = singular(assign.group(2));
            ops.put(new JSONObject().put("op", "define_relationship")
                    .put("name", from + "_" + to).put("from", from).put("to", to));
        } else if (store.find()) {
            String entityName = singular(store.group(1));
            String fieldName = Identifiers.sanitize(trimNoise(store.group(2)));
            JSONObject field = new JSONObject().put("name", fieldName).put("type", "text");
            if (m.toLowerCase().contains("encrypt"))
                field.put("encrypted", true);
            ops.put(new JSONObject().put("op", "add_field")
                    .put("entity", entityName).put("field", field));
        } else if (form.find()) {
            String plural = form.group(1).toLowerCase();
            String entityName = singular(plural);
            JSONObject define = new JSONObject().put("op", "define_form")
                    .put("name", plural).put("entity", entityName);
            //  "... I first select the client, then a grid shows that client's
            //  projects": the parent goes ON the screen, not in the popup.
            Matcher scope = SCOPE.matcher(m);
            if (scope.find()) {
                String field = referenceFieldTo(catalogContext, entityName, scopeWord(scope));
                if (field != null)
                    define.put("scope_field", field);
            }
            ops.put(define);
            if (m.toLowerCase().contains("button")  ||  m.toLowerCase().contains("navigation"))
                ops.put(new JSONObject().put("op", "add_nav_item").put("form", plural));
        } else if (SCOPE.matcher(m).find()) {
            //  The same instruction about a form that already exists.
            Matcher scope = SCOPE.matcher(m);
            scope.find();
            String parent = scopeWord(scope);
            String formName = scopedFormName(catalogContext, m, parent);
            String field = formName == null ? null
                    : referenceFieldTo(catalogContext, entityOf(catalogContext, formName), parent);
            if (formName != null  &&  field != null)
                ops.put(new JSONObject().put("op", "set_form_scope")
                        .put("form", formName).put("field", field));
        } else if (m.toLowerCase().contains("different order")  &&  reorder.find()) {
            JSONArray order = new JSONArray();
            for (String part : splitList(reorder.group(1)))
                order.put(Identifiers.sanitize(part));
            String formName = formMatching(catalogContext, order);
            if (formName != null)
                ops.put(new JSONObject().put("op", "reorder_form_fields")
                        .put("form", formName).put("order", order));
        } else if (entity.find()) {
            String entityName = singular(entity.group(1));
            JSONArray fields = new JSONArray();
            Matcher f = FIELDS.matcher(m);
            if (f.find())
                for (String part : splitList(f.group(1))) {
                    String name = Identifiers.sanitize(trimNoise(part));
                    if (name.isEmpty())
                        continue;
                    JSONObject spec = new JSONObject().put("name", name)
                            .put("type", name.contains("date") ? "date" : "text");
                    if ("name".equals(name))
                        spec.put("required", true);
                    fields.put(spec);
                }
            ops.put(new JSONObject().put("op", "define_entity")
                    .put("name", entityName).put("fields", fields));
        }

        JSONObject out = new JSONObject();
        StringBuilder kinds = new StringBuilder();
        for (int i = 0; i < ops.length(); i++) {
            if (kinds.length() > 0)
                kinds.append(", ");
            kinds.append(ops.getJSONObject(i).getString("op"));
        }
        out.put("summary", ops.length() == 0
                ? "I could not compile that into build operations."
                : "I will apply: " + kinds + ".");
        out.put("ops", ops);
        return out;
    }

    /**
     * True when a Use-mode message looks like a build instruction — the
     * classifier guard that suggests switching to Build mode rather than
     * silently guessing (LLMBase-Spec.md §6.6).
     */
    public static boolean isBuildShaped(String message) {
        if (message == null)
            return false;
        String m = message.toLowerCase();
        return ENTITY.matcher(m).find()  ||  STORE.matcher(m).find()
                ||  FORM.matcher(m).find()  ||  ASSIGN.matcher(m).find()
                ||  SCOPE.matcher(m).find()  ||  m.contains("different order");
    }

    // ---------------------------------------------------------------- helpers

    /** employees → employee, companies → company; already-singular words pass through. */
    public static String singular(String word) {
        String w = word.toLowerCase().trim();
        if (w.endsWith("ies"))
            return w.substring(0, w.length() - 3) + "y";
        if (w.endsWith("ses"))
            return w.substring(0, w.length() - 2);
        if (w.endsWith("s")  &&  !w.endsWith("ss"))
            return w.substring(0, w.length() - 1);
        return w;
    }

    private static List<String> splitList(String text) {
        List<String> out = new ArrayList<>();
        for (String part : text.split(",|\\band\\b")) {
            String p = part.trim();
            if (!p.isEmpty())
                out.add(p);
        }
        return out;
    }

    /** Strip leading articles/possessives from a field phrase. */
    private static String trimNoise(String phrase) {
        return phrase.trim().replaceAll("^(?:a|an|the|their|its)\\s+", "");
    }

    /** Whichever alternative of {@link #SCOPE} matched — the parent the user selects first. */
    private static String scopeWord(Matcher scope) {
        for (int g = 1; g <= scope.groupCount(); g++)
            if (scope.group(g) != null)
                return scope.group(g);
        return "";
    }

    /**
     * The named entity's reference field pointing at the named parent record type —
     * matched by what it references, else by its own name.  Null when there is none.
     */
    private static String referenceFieldTo(JSONObject catalogContext, String entityName, String parent) {
        if (catalogContext == null  ||  entityName == null)
            return null;
        String want = singular(parent);
        JSONArray entities = catalogContext.getJSONArray("entities", true);
        for (int i = 0; i < entities.length(); i++) {
            JSONObject e = entities.getJSONObject(i);
            if (!entityName.equals(e.getString("name", "")))
                continue;
            String byName = null;
            JSONArray fields = e.getJSONArray("fields", true);
            for (int j = 0; j < fields.length(); j++) {
                JSONObject f = fields.getJSONObject(j);
                if (!"reference".equals(f.getString("type", "")))
                    continue;
                if (want.equals(f.getString("refEntity", "")))
                    return f.getString("name");
                if (want.equals(f.getString("name", "")))
                    byName = f.getString("name");
            }
            return byName;
        }
        return null;
    }

    /** The entity a form is built over, or null. */
    private static String entityOf(JSONObject catalogContext, String formName) {
        if (catalogContext == null)
            return null;
        JSONArray forms = catalogContext.getJSONArray("forms", true);
        for (int i = 0; i < forms.length(); i++)
            if (formName.equals(forms.getJSONObject(i).getString("name", "")))
                return forms.getJSONObject(i).getString("entity", null);
        return null;
    }

    /**
     * The form a scope instruction is about: the one named as "the X screen" when the
     * message says so, else the only form whose entity references the named parent.
     * Null when nothing matches or the choice is ambiguous.
     */
    private static String scopedFormName(JSONObject catalogContext, String message, String parent) {
        if (catalogContext == null)
            return null;
        JSONArray forms = catalogContext.getJSONArray("forms", true);
        Matcher on = ON_SCREEN.matcher(message);
        if (on.find()) {
            String word = on.group(1).toLowerCase();
            for (int i = 0; i < forms.length(); i++) {
                JSONObject f = forms.getJSONObject(i);
                if (word.equals(f.getString("name", ""))
                        ||  singular(word).equals(f.getString("entity", "")))
                    return f.getString("name");
            }
            return null;
        }
        String match = null;
        for (int i = 0; i < forms.length(); i++) {
            JSONObject f = forms.getJSONObject(i);
            if (referenceFieldTo(catalogContext, f.getString("entity", ""), parent) == null)
                continue;
            if (match != null)
                return null;   // ambiguous
            match = f.getString("name");
        }
        return match;
    }

    /**
     * The single form whose fields contain every mentioned field name, or —
     * when exactly one form exists — that form.  Null when ambiguous.
     */
    private static String formMatching(JSONObject catalogContext, JSONArray mentioned) {
        if (catalogContext == null)
            return null;
        JSONArray forms = catalogContext.getJSONArray("forms", true);
        if (forms.length() == 1)
            return forms.getJSONObject(0).getString("name");
        String match = null;
        for (int i = 0; i < forms.length(); i++) {
            JSONObject form = forms.getJSONObject(i);
            java.util.Set<String> names = new java.util.HashSet<>();
            JSONArray fields = form.getJSONArray("fields", true);
            for (int j = 0; j < fields.length(); j++)
                names.add(fields.getJSONObject(j).getString("name"));
            boolean all = true;
            for (int j = 0; j < mentioned.length(); j++)
                if (!names.contains(mentioned.getString(j))) {
                    all = false;
                    break;
                }
            if (all) {
                if (match != null)
                    return null;   // ambiguous
                match = form.getString("name");
            }
        }
        return match;
    }
}
