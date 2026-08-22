package com.llmbase.builder;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

/**
 * Deterministic, human-readable descriptions of build ops — the plan the user
 * confirms (LLMBase-Spec.md M8).  The LLM's summary is one sentence of intent;
 * THESE lines are derived from the ops themselves, so what the user reads is
 * exactly what will run, not what the model says will run.
 */
public final class OpDescriber {

    private OpDescriber() {}

    /** One line per op. */
    public static JSONArray describe(JSONArray ops) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < ops.length(); i++)
            out.put(describeOne(ops.getJSONObject(i)));
        return out;
    }

    private static String describeOne(JSONObject op) {
        String kind = op.getString("op", "?");
        switch (kind) {
            case "define_entity": {
                JSONArray fields = op.getJSONArray("fields", true);
                StringBuilder s = new StringBuilder("Create record type '" + op.getString("name")
                        + "' with " + fields.length() + " field(s): ");
                for (int i = 0; i < fields.length(); i++) {
                    JSONObject f = fields.getJSONObject(i);
                    if (i > 0)
                        s.append(", ");
                    s.append(f.getString("name")).append(" (").append(f.getString("type"));
                    if (f.getBoolean("required", false))
                        s.append(", required");
                    if (f.getBoolean("encrypted", false))
                        s.append(", ENCRYPTED");
                    s.append(')');
                }
                return s.toString();
            }
            case "add_field": {
                JSONObject f = op.getJSONObject("field");
                return "Add field '" + f.getString("name") + "' (" + f.getString("type")
                        + (f.getBoolean("required", false) ? ", required" : "")
                        + (f.getBoolean("encrypted", false) ? ", ENCRYPTED" : "")
                        + ") to '" + op.getString("entity") + "'";
            }
            case "alter_field":
                return "Change field '" + op.getString("field") + "' of '" + op.getString("entity")
                        + "': " + op.getJSONObject("set").toString();
            case "rename_field":
                return "Rename field '" + op.getString("from") + "' of '" + op.getString("entity")
                        + "' to '" + op.getString("to") + "'";
            case "remove_field":
                return "Hide field '" + op.getString("field") + "' of '" + op.getString("entity")
                        + "' (reversible; the data stays)";
            case "drop_field_data":
                return "DESTROY field '" + op.getString("field") + "' of '" + op.getString("entity")
                        + "' AND ALL ITS DATA";
            case "define_lookup":
                return "Create choice list '" + op.getString("name") + "' with "
                        + op.getJSONArray("values", true).length() + " value(s)";
            case "define_relationship":
                return "Let each '" + op.getString("from") + "' be assigned to many '"
                        + op.getString("to") + "' records (and vice versa)";
            case "remove_relationship":
                return "Hide relationship '" + op.getString("name") + "' (reversible)";
            case "drop_relationship_data":
                return "DESTROY relationship '" + op.getString("name") + "' AND ALL ITS ASSIGNMENTS";
            case "define_form": {
                String scope = op.getString("scope_field", "");
                return "Create input form '" + op.getString("name") + "' over '"
                        + op.getString("entity") + "'"
                        + (scope.trim().isEmpty() ? ""
                            : ", with '" + scope + "' selected at the top of the screen before anything else");
            }
            case "reorder_form_fields":
                return "Reorder form '" + op.getString("form") + "' to: "
                        + String.join(", ", toList(op.getJSONArray("order", true)));
            case "set_form_scope": {
                String field = op.getString("field", "");
                return field.trim().isEmpty()
                        ? "Remove the top-of-screen selector from form '" + op.getString("form")
                          + "' (it will list all records again)"
                        : "On form '" + op.getString("form") + "', put '" + field
                          + "' at the top of the screen as the first thing to select: the list shows"
                          + " only the selected one's records, and new records are filed under it";
            }
            case "add_nav_item":
                return "Add navigation button '" + op.getString("label", op.getString("form"))
                        + "'";
            case "remove_nav_item":
                return "Remove the navigation button for form '" + op.getString("form") + "'";
            case "rename_entity":
                return "Rename record type '" + op.getString("from") + "' to '"
                        + op.getString("to") + "'";
            case "alter_entity":
                return "Change record type '" + op.getString("name") + "': "
                        + op.getJSONObject("set").toString();
            case "remove_entity":
                return "Hide record type '" + op.getString("name")
                        + "' and its forms (reversible; the data stays)";
            case "drop_entity_data":
                return "DESTROY record type '" + op.getString("name") + "' AND ALL ITS DATA";
            default:
                return kind;
        }
    }

    private static java.util.List<String> toList(JSONArray arr) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < arr.length(); i++)
            out.add(arr.getString(i));
        return out;
    }
}
