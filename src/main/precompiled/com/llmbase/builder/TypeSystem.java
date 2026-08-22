package com.llmbase.builder;

import java.util.Set;

/**
 * The fixed field type system (LLMBase-Spec.md §5): each type maps to a
 * PostgreSQL column and (in M4) a Kiss component.  The LLM only ever picks
 * from this list; the engine owns the DDL.
 */
public final class TypeSystem {

    private TypeSystem() {}

    public static final Set<String> TYPES = Set.of(
            "text", "longtext", "integer", "money", "decimal", "date", "time",
            "datetime", "boolean", "lookup", "reference");

    /** Types whose values are searched by the generic list search. */
    public static final Set<String> SEARCHABLE = Set.of("text", "longtext", "lookup");

    public static boolean isValid(String type) {
        return type != null  &&  TYPES.contains(type);
    }

    /**
     * The PostgreSQL column type for a field.  Encrypted fields (text only)
     * store Base64 ciphertext, so they stay text.
     *
     * @param type       the field type (must be valid)
     * @param refTable   the referenced dynamic table for type reference (d_...)
     */
    public static String columnDdl(String type, String refTable) {
        switch (type) {
            case "text":
            case "longtext":
                return "text";
            case "integer":                      // plain integer
            case "date":                         // Kiss YYYYMMDD convention
            case "time":                         // Kiss HHMM convention
                return "integer";
            case "money":
                return "numeric(14,2)";
            case "decimal":
                return "numeric(18,6)";
            case "datetime":
                return "timestamp";
            case "boolean":
                return "boolean";
            case "lookup":
                return "varchar(120)";
            case "reference":
                return "bigint references " + refTable + "(id)";
            default:
                throw new IllegalArgumentException("Unknown field type: " + type);
        }
    }
}
