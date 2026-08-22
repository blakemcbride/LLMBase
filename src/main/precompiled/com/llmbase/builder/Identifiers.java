package com.llmbase.builder;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Engine-owned identifier rules (LLMBase-Spec.md §5).  Every entity, field,
 * lookup, relationship, and form name is sanitized and checked HERE — never
 * taken raw from an instruction (or, later, from the LLM).  Values are always
 * parameterized; identifiers only ever come from the catalog, which only ever
 * holds names this class has approved.
 */
public final class Identifiers {

    private Identifiers() {}

    /** lowercase snake_case, starting with a letter, at most 48 characters. */
    private static final Pattern VALID = Pattern.compile("[a-z][a-z0-9_]{0,47}");

    /** Reserved column names every dynamic table already owns. */
    public static final Set<String> FIXED_COLUMNS = Set.of("id", "created_at", "updated_at");

    /** PostgreSQL reserved words (and common trouble words) rejected as identifiers. */
    private static final Set<String> RESERVED = Set.of(
            "all", "analyse", "analyze", "and", "any", "array", "as", "asc", "asymmetric",
            "authorization", "between", "binary", "both", "case", "cast", "check", "collate",
            "collation", "column", "concurrently", "constraint", "create", "cross",
            "current_catalog", "current_date", "current_role", "current_schema",
            "current_time", "current_timestamp", "current_user", "default", "deferrable",
            "delete", "desc", "distinct", "do", "drop", "else", "end", "except", "false",
            "fetch", "for", "foreign", "freeze", "from", "full", "grant", "group", "having",
            "ilike", "in", "index", "initially", "inner", "insert", "intersect", "into",
            "is", "isnull", "join", "lateral", "leading", "left", "like", "limit",
            "localtime", "localtimestamp", "natural", "not", "notnull", "null", "offset",
            "on", "only", "or", "order", "outer", "overlaps", "placing", "primary",
            "references", "returning", "right", "select", "session_user", "similar",
            "some", "symmetric", "table", "tablesample", "then", "to", "trailing", "true",
            "union", "unique", "update", "user", "using", "variadic", "verbose", "when",
            "where", "window", "with");

    /**
     * Canonicalize a proposed name: lowercase, runs of non-alphanumerics become
     * single underscores, leading/trailing underscores stripped.  Returns the
     * canonical form — which may still be invalid; call {@link #check}.
     */
    public static String sanitize(String raw) {
        if (raw == null)
            return "";
        return raw.trim().toLowerCase()
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
    }

    /**
     * Why a canonical name is not usable as an identifier, or null when it is.
     *
     * @param name     the canonical (already sanitized) name
     * @param isColumn true for field names (additionally rejects the fixed
     *                 dynamic-table columns id/created_at/updated_at)
     */
    public static String check(String name, boolean isColumn) {
        if (name == null  ||  name.isEmpty())
            return "the name is empty after sanitization";
        if (!VALID.matcher(name).matches())
            return "'" + name + "' must be lowercase snake_case, start with a letter, and be at most 48 characters";
        if (RESERVED.contains(name))
            return "'" + name + "' is a reserved word";
        if (name.startsWith("app_")  ||  name.startsWith("llm_")  ||  name.startsWith("d_"))
            return "'" + name + "' uses a reserved prefix (app_, llm_, d_)";
        if (isColumn  &&  FIXED_COLUMNS.contains(name))
            return "'" + name + "' is a fixed column every record already has";
        return null;
    }

    /**
     * A human label derived from a canonical name: underscores become spaces,
     * each word capitalized ("start_date" → "Start Date").
     */
    public static String labelFrom(String name) {
        StringBuilder sb = new StringBuilder();
        for (String word : name.split("_")) {
            if (word.isEmpty())
                continue;
            if (sb.length() > 0)
                sb.append(' ');
            sb.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return sb.toString();
    }
}
