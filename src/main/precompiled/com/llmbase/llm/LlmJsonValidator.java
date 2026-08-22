package com.llmbase.llm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.kissweb.json.JSONArray;
import org.kissweb.json.JSONObject;

/**
 * Parses and validates LLM structured output.  Models wrap JSON in prose or code
 * fences and drop fields; nothing an LLM returns is used before it passes here
 * (coding standard: "validate all LLM structured output before use").
 */
public final class LlmJsonValidator {

    private LlmJsonValidator() {}

    /** Expected field types for a {@link Spec}. */
    public enum FieldType { STRING, NUMBER, ARRAY, OBJECT, BOOLEAN }

    /**
     * A minimal output contract: required fields with types, optional fields with
     * types.  Deliberately small — the point is rejecting garbage early, not full
     * JSON-Schema.
     */
    public static final class Spec {
        final Map<String, FieldType> required = new LinkedHashMap<>();
        final Map<String, FieldType> optional = new LinkedHashMap<>();

        public Spec require(String field, FieldType type) {
            required.put(field, type);
            return this;
        }

        public Spec allow(String field, FieldType type) {
            optional.put(field, type);
            return this;
        }
    }

    /**
     * Extract the first JSON object from raw model output (tolerating code fences and
     * surrounding prose) and validate it against the spec.
     *
     * @throws LlmException when no JSON object can be found or a field is missing/mistyped
     */
    public static JSONObject parseAndValidate(String raw, Spec spec) throws LlmException {
        JSONObject json = extractJson(raw);
        List<String> problems = validate(json, spec);
        if (!problems.isEmpty())
            throw new LlmException("LLM output failed validation: " + String.join("; ", problems));
        return json;
    }

    /**
     * Pull the first top-level JSON object out of raw text.
     */
    public static JSONObject extractJson(String raw) throws LlmException {
        if (raw == null  ||  raw.trim().isEmpty())
            throw new LlmException("LLM returned empty output");
        String s = raw.trim();
        //  Strip a ```json ... ``` (or plain ```) fence when present.
        if (s.startsWith("```")) {
            int firstNewline = s.indexOf('\n');
            int lastFence = s.lastIndexOf("```");
            if (firstNewline >= 0  &&  lastFence > firstNewline)
                s = s.substring(firstNewline + 1, lastFence).trim();
        }
        int start = s.indexOf('{');
        if (start < 0)
            throw new LlmException("LLM output contains no JSON object");
        //  Find the matching closing brace (string-aware).
        int depth = 0;
        boolean inString = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (c == '\\')
                    i++;
                else if (c == '"')
                    inString = false;
                continue;
            }
            if (c == '"')
                inString = true;
            else if (c == '{')
                depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) {
                    try {
                        return new JSONObject(s.substring(start, i + 1));
                    } catch (Exception e) {
                        throw new LlmException("LLM output is not parseable JSON: " + e.getMessage());
                    }
                }
            }
        }
        throw new LlmException("LLM output contains an unterminated JSON object");
    }

    /**
     * Check the object against the spec; returns a list of problems (empty = valid).
     */
    public static List<String> validate(JSONObject json, Spec spec) {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, FieldType> e : spec.required.entrySet()) {
            if (!json.has(e.getKey())  ||  json.isNull(e.getKey())) {
                problems.add("missing required field '" + e.getKey() + "'");
                continue;
            }
            checkType(json, e.getKey(), e.getValue(), problems);
        }
        for (Map.Entry<String, FieldType> e : spec.optional.entrySet())
            if (json.has(e.getKey())  &&  !json.isNull(e.getKey()))
                checkType(json, e.getKey(), e.getValue(), problems);
        return problems;
    }

    private static void checkType(JSONObject json, String field, FieldType type, List<String> problems) {
        Object v = json.get(field);
        boolean ok;
        switch (type) {
            case STRING:  ok = v instanceof String;      break;
            case NUMBER:  ok = v instanceof Number;      break;
            case ARRAY:   ok = v instanceof JSONArray;   break;
            case OBJECT:  ok = v instanceof JSONObject;  break;
            case BOOLEAN: ok = v instanceof Boolean;     break;
            default:      ok = false;
        }
        if (!ok)
            problems.add("field '" + field + "' should be " + type.name().toLowerCase()
                    + " but is " + v.getClass().getSimpleName());
    }
}
