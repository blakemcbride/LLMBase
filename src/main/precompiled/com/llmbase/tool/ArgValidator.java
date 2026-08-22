package com.llmbase.tool;

import java.util.ArrayList;
import java.util.List;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

/**
 * Validates tool arguments against the JSON-Schema subset LLMBase tools declare:
 * object schemas with typed properties (<code>string | number | integer | boolean |
 * array | object</code>), a <code>required</code> list, and optional <code>enum</code> values on
 * string properties.  Unknown argument names are rejected — a tool call carries
 * exactly what the schema declares.
 */
public final class ArgValidator {

    private ArgValidator() {}

    /**
     * Returns the list of problems (empty = valid).
     */
    public static List<String> validate(JSONObject schema, JSONObject args) {
        List<String> problems = new ArrayList<>();
        if (args == null)
            args = new JSONObject();
        JSONObject properties = schema.has("properties") ? schema.getJSONObject("properties") : new JSONObject();

        //  Required fields present?
        if (schema.has("required")) {
            JSONArray required = schema.getJSONArray("required");
            for (int i = 0; i < required.length(); i++) {
                String name = required.getString(i);
                if (!args.has(name)  ||  args.isNull(name))
                    problems.add("missing required argument '" + name + "'");
            }
        }

        //  Every supplied argument declared and correctly typed?
        for (String name : args.keySet()) {
            if (!properties.has(name)) {
                problems.add("unknown argument '" + name + "'");
                continue;
            }
            if (args.isNull(name))
                continue;
            JSONObject prop = properties.getJSONObject(name);
            String type = prop.getString("type", "string");
            Object v = args.get(name);
            if (!typeMatches(type, v)) {
                problems.add("argument '" + name + "' should be " + type);
                continue;
            }
            if (prop.has("enum")) {
                JSONArray allowed = prop.getJSONArray("enum");
                boolean found = false;
                for (int i = 0; i < allowed.length(); i++)
                    if (allowed.get(i).equals(v))
                        found = true;
                if (!found)
                    problems.add("argument '" + name + "' must be one of " + allowed);
            }
        }
        return problems;
    }

    private static boolean typeMatches(String type, Object v) {
        switch (type) {
            case "string":  return v instanceof String;
            case "number":  return v instanceof Number;
            case "integer": return v instanceof Integer  ||  v instanceof Long;
            case "boolean": return v instanceof Boolean;
            case "array":   return v instanceof JSONArray;
            case "object":  return v instanceof JSONObject;
            case "any":     return true;   // dynamic-entity fields coerce downstream
            default:        return false;
        }
    }

    /**
     * Convenience builder for a property definition.
     */
    public static JSONObject prop(String type, String description) {
        JSONObject p = new JSONObject();
        p.put("type", type);
        p.put("description", description);
        return p;
    }

    /**
     * Convenience builder for an object schema.
     */
    public static JSONObject objectSchema(JSONObject properties, String... required) {
        JSONObject schema = new JSONObject();
        schema.put("type", "object");
        schema.put("properties", properties);
        JSONArray req = new JSONArray();
        for (String r : required)
            req.put(r);
        schema.put("required", req);
        return schema;
    }
}
