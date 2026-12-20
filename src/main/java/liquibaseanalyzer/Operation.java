package liquibaseanalyzer;

import java.util.*;
import java.util.regex.*;

/** What a migration does, in the same terms for Liquibase changes and raw SQL. */
record Operation(Kind kind, String table, String columns, String detail, Set<Flag> flags, int line, String code) {
    enum Kind { CREATE_TABLE, DROP_TABLE, RENAME_TABLE, TRUNCATE, ADD_COLUMN, DROP_COLUMN, RENAME_COLUMN, ALTER_TYPE, SET_NOT_NULL, CREATE_INDEX, DROP_INDEX,
        FOREIGN_KEY, UNIQUE, PRIMARY_KEY, CHECK, VALIDATE, UPDATE, DELETE }

    enum Flag { CONCURRENT, NOT_VALID, USING_INDEX, NOT_NULL, DEFAULT, VOLATILE_DEFAULT, WHERE, TEMPORARY, IN_BLOCK }

    private static final String NAME = "((?:[\\w$]+\\.)?[\\w$]+)";
    private static final String VOLATILE = "\\b(gen_random_uuid|uuid_generate_v\\w+|random|clock_timestamp|nextval|timeofday)\\b|\\b(big|small)?serial\\d?\\b|generated (always|by default)";

    boolean has(Flag f) { return flags.contains(f); }

    static String table(String raw) { return raw == null ? "" : raw.replaceAll("[\"`]", "").toLowerCase(Locale.ROOT).replaceFirst("^public\\.", ""); }

    // ---- SQL ------------------------------------------------------------------------------

    static List<Operation> fromSql(Sql.Statement st) {
        List<Operation> out = new ArrayList<>();
        List<Sql.Statement> block = Sql.block(st);
        if (!block.isEmpty()) {
            for (Sql.Statement b : block) for (Operation o : fromSql(b)) { EnumSet<Flag> f = EnumSet.of(Flag.IN_BLOCK); f.addAll(o.flags()); out.add(new Operation(o.kind(), o.table(), o.columns(), o.detail(), f, o.line(), o.code())); }
            return out;
        }
        String s = Sql.normal(st.text());
        Matcher m;
        if ((m = match(s, "^create (?:global |local )?(temp(?:orary)? |unlogged )?table (?:if not exists )?" + NAME)) != null) {
            out.add(new Operation(Kind.CREATE_TABLE, table(m.group(2)), "", "", m.group(1) != null && m.group(1).startsWith("temp") ? EnumSet.of(Flag.TEMPORARY) : EnumSet.noneOf(Flag.class), st.line(), st.text()));
            for (Matcher k = Pattern.compile("foreign key \\(([^)]*)\\)").matcher(s); k.find(); ) out.add(op(Kind.FOREIGN_KEY, table(m.group(2)), k.group(1), "", st));
            for (Matcher k = Pattern.compile("(?:unique|primary key) \\(([^)]*)\\)").matcher(s); k.find(); ) out.add(op(Kind.UNIQUE, table(m.group(2)), k.group(1), "", st));
        } else if ((m = match(s, "^drop table (?:if exists )?" + NAME)) != null) out.add(op(Kind.DROP_TABLE, table(m.group(1)), "", "", st));
        else if ((m = match(s, "^truncate (?:table )?(?:only )?" + NAME)) != null) out.add(op(Kind.TRUNCATE, table(m.group(1)), "", "", st));
        else if ((m = match(s, "^create (?:unique )?index (concurrently )?(?:if not exists )?(?:" + NAME + " )?on (?:only )?" + NAME + "(?: using \\w+)? ?\\((.*)\\)")) != null)
            out.add(op(Kind.CREATE_INDEX, table(m.group(3)), m.group(4), m.group(2), st, m.group(1) != null ? Flag.CONCURRENT : null));
        else if ((m = match(s, "^drop index (concurrently )?(?:if exists )?" + NAME)) != null) out.add(op(Kind.DROP_INDEX, "", "", m.group(2), st, m.group(1) != null ? Flag.CONCURRENT : null));
        else if ((m = match(s, "^update (?:only )?" + NAME)) != null) out.add(op(Kind.UPDATE, table(m.group(1)), "", "", st, s.contains(" where ") ? Flag.WHERE : null));
        else if ((m = match(s, "^delete from (?:only )?" + NAME)) != null) out.add(op(Kind.DELETE, table(m.group(1)), "", "", st, s.contains(" where ") ? Flag.WHERE : null));
        else if ((m = match(s, "^alter table (?:if exists )?(?:only )?" + NAME + " (.*)$")) != null) for (String a : Sql.list(m.group(2))) alter(table(m.group(1)), a, st, out);
        return out;
    }

    private static void alter(String table, String a, Sql.Statement st, List<Operation> out) {
        Matcher m;
        if ((m = match(a, "^rename to " + NAME)) != null) out.add(op(Kind.RENAME_TABLE, table, "", m.group(1), st));
        else if ((m = match(a, "^rename (?:column )?(?!constraint)" + NAME + " to " + NAME)) != null) out.add(op(Kind.RENAME_COLUMN, table, m.group(1), m.group(2), st));
        else if ((m = match(a, "^validate constraint " + NAME)) != null) out.add(op(Kind.VALIDATE, table, "", m.group(1), st));
        else if ((m = match(a, "^drop (?:column )?(?!constraint)(?:if exists )?" + NAME)) != null) out.add(op(Kind.DROP_COLUMN, table, m.group(1), "", st));
        else if ((m = match(a, "^alter (?:column )?" + NAME + " (?:set data )?type (.*)")) != null) out.add(op(Kind.ALTER_TYPE, table, m.group(1), m.group(2), st));
        else if ((m = match(a, "^alter (?:column )?" + NAME + " set not null")) != null) out.add(op(Kind.SET_NOT_NULL, table, m.group(1), "", st));
        else if ((m = match(a, "^add (?:constraint " + NAME + " )?(foreign key|unique|primary key|check)\\b(.*)")) != null) {
            Kind k = switch (m.group(2)) { case "foreign key" -> Kind.FOREIGN_KEY; case "unique" -> Kind.UNIQUE; case "check" -> Kind.CHECK; default -> Kind.PRIMARY_KEY; };
            Matcher cols = Pattern.compile("\\((.*?)\\)").matcher(m.group(3));
            boolean found = cols.find();
            String detail = k == Kind.CHECK ? m.group(3) : Objects.toString(m.group(1), "");
            out.add(op(k, table, found ? cols.group(1) : "", detail, st, a.contains("not valid") ? Flag.NOT_VALID : a.contains("using index") ? Flag.USING_INDEX : null));
        } else if ((m = match(a, "^add (?:column )?(?!constraint)(?:if not exists )?" + NAME + " (.*)")) != null) {
            String def = m.group(2);
            out.add(column(table, m.group(1), def, def.contains("not null") || def.contains("primary key"), def.contains(" default "), st.line(), st.text()));
            if (def.contains(" references ")) out.add(op(Kind.FOREIGN_KEY, table, m.group(1), "", st, Flag.NOT_VALID));
        }
    }

    private static Operation column(String table, String name, String def, boolean notNull, boolean hasDefault, int line, String code) {
        EnumSet<Flag> f = EnumSet.noneOf(Flag.class);
        if (notNull) f.add(Flag.NOT_NULL);
        if (hasDefault) f.add(Flag.DEFAULT);
        if (Pattern.compile(VOLATILE).matcher(def).find()) f.add(Flag.VOLATILE_DEFAULT);
        return new Operation(Kind.ADD_COLUMN, table, name, def, f, line, code);
    }

    private static Matcher match(String s, String regex) {
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.find() ? m : null;
    }

    private static Operation op(Kind k, String table, String columns, String detail, Sql.Statement st, Flag... flags) {
        EnumSet<Flag> f = EnumSet.noneOf(Flag.class);
        for (Flag x : flags) if (x != null) f.add(x);
        return new Operation(k, table, columns.strip(), Objects.toString(detail, ""), f, st.line(), st.text());
    }

    // ---- Liquibase changes ----------------------------------------------------------------

    static List<Operation> fromChange(Node c) {
        List<Operation> out = new ArrayList<>();
        String table = table(c.get("tableName"));
        Sql.Statement st = new Sql.Statement(describe(c), c.line);
        switch (c.name) {
            case "createTable" -> {
                out.add(op(Kind.CREATE_TABLE, table, "", "", st));
                for (Node col : c.all("column")) { Node k = col.first("constraints"); if (k != null && (k.get("foreignKeyName") != null || k.get("references") != null)) out.add(op(Kind.FOREIGN_KEY, table, low(col.get("name")), "", st)); }
            }
            case "dropTable" -> out.add(op(Kind.DROP_TABLE, table, "", "", st));
            case "renameTable" -> out.add(op(Kind.RENAME_TABLE, table(c.get("oldTableName")), "", low(c.get("newTableName")), st));
            case "renameColumn" -> out.add(op(Kind.RENAME_COLUMN, table, low(c.get("oldColumnName")), low(c.get("newColumnName")), st));
            case "dropColumn" -> {
                if (c.get("columnName") != null) out.add(op(Kind.DROP_COLUMN, table, low(c.get("columnName")), "", st));
                for (Node col : c.all("column")) out.add(op(Kind.DROP_COLUMN, table, low(col.get("name")), "", st));
            }
            case "modifyDataType" -> out.add(op(Kind.ALTER_TYPE, table, low(c.get("columnName")), low(c.get("newDataType")), st));
            case "addNotNullConstraint" -> out.add(op(Kind.SET_NOT_NULL, table, low(c.get("columnName")), "", st));
            case "createIndex" -> out.add(op(Kind.CREATE_INDEX, table, String.join(",", c.all("column").stream().map(x -> low(x.get("name"))).toList()), low(c.get("indexName")), st));
            case "dropIndex" -> out.add(op(Kind.DROP_INDEX, table, "", low(c.get("indexName")), st));
            case "addForeignKeyConstraint" -> out.add(op(Kind.FOREIGN_KEY, table(c.get("baseTableName")), low(c.get("baseColumnNames")), low(c.get("constraintName")), st, "false".equals(c.get("validate")) ? Flag.NOT_VALID : null));
            case "addUniqueConstraint" -> out.add(op(Kind.UNIQUE, table, low(c.get("columnNames")), "", st, c.get("forIndexName") != null ? Flag.USING_INDEX : null));
            case "addPrimaryKey" -> out.add(op(Kind.PRIMARY_KEY, table, low(c.get("columnNames")), "", st, c.get("forIndexName") != null ? Flag.USING_INDEX : null));
            case "update" -> out.add(op(Kind.UPDATE, table, "", "", st, where(c)));
            case "delete" -> out.add(op(Kind.DELETE, table, "", "", st, where(c)));
            case "addColumn" -> {
                for (Node col : c.all("column")) {
                    Node k = col.first("constraints");
                    String def = low(col.get("type")) + " " + low(col.get("defaultValueComputed")) + " " + low(col.get("defaultValueSequenceNext") != null ? "nextval" : "") + (col.is("autoIncrement") ? " serial" : "");
                    boolean notNull = k != null && ("false".equals(k.get("nullable")) || k.is("primaryKey"));
                    boolean hasDefault = col.attrs.keySet().stream().anyMatch(a -> a.startsWith("defaultValue"));
                    out.add(column(table, low(col.get("name")), def, notNull, hasDefault, c.line, st.text()));
                    if (col.attrs.keySet().stream().anyMatch(a -> a.matches("value.*"))) out.add(op(Kind.UPDATE, table, "", "", st));
                    if (k != null && k.get("foreignKeyName") != null) out.add(op(Kind.FOREIGN_KEY, table, low(col.get("name")), "", st, Flag.NOT_VALID));
                }
            }
            default -> { }
        }
        return out;
    }

    private static Flag where(Node c) { return c.first("where") != null || c.get("where") != null ? Flag.WHERE : null; }

    private static String low(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT).strip(); }

    private static String describe(Node c) {
        StringBuilder s = new StringBuilder(c.name);
        c.attrs.forEach((k, v) -> s.append(' ').append(k).append('=').append(v));
        for (Node n : c.children) s.append("\n  ").append(describe(n).replace("\n", "\n  "));
        return s.toString();
    }
}
