package com.llmbase.util;

import org.kissweb.json.JSONObject;

/**
 * Helpers for the <code>*_json</code> text columns in the LLMBase schema.
 */
public final class Json {

    private Json() {}

    /** Serialize for a nullable JSON column (null stays null). */
    public static String toDb(JSONObject o) {
        return o == null ? null : o.toString();
    }

    /** Serialize for a NOT NULL JSON column (null becomes an empty object). */
    public static String toDbOrEmpty(JSONObject o) {
        return o == null ? "{}" : o.toString();
    }

    /** Parse a JSON column value; null/blank yields null. */
    public static JSONObject parse(String s) {
        if (s == null || s.trim().isEmpty())
            return null;
        return new JSONObject(s);
    }
}
