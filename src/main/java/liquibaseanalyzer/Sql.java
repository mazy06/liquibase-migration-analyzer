package liquibaseanalyzer;

import java.util.*;

/** Just enough SQL reading: split into statements, drop comments and tell words from strings. */
final class Sql {
    record Statement(String text, int line) {}

    private Sql() {}

    static List<Statement> split(String sql, int firstLine) {
        List<Statement> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int line = firstLine, start = -1;
        for (int i = 0; i < sql.length(); ) {
            char c = sql.charAt(i);
            int end = i + 1;
            boolean comment = false;
            if (sql.startsWith("--", i)) { end = until(sql, "\n", i, false); comment = true; }
            else if (sql.startsWith("/*", i)) { end = until(sql, "*/", i + 2, true); comment = true; }
            else if (c == '\'' || c == '"') end = until(sql, String.valueOf(c), i + 1, true);
            else if (c == '$') {
                int close = sql.indexOf('$', i + 1);
                if (close > 0 && sql.substring(i + 1, close).matches("\\w*")) { String tag = sql.substring(i, close + 1); end = until(sql, tag, close + 1, true); }
            }
            String piece = sql.substring(i, end);
            if (c == ';' ) { add(out, cur, start); start = -1; }
            else if (comment) cur.append(' ');
            else { if (start < 0 && !piece.isBlank()) start = line; cur.append(piece); }
            line += (int) piece.chars().filter(x -> x == '\n').count();
            i = end;
        }
        add(out, cur, start);
        return out;
    }

    private static int until(String s, String end, int from, boolean include) {
        int i = s.indexOf(end, from);
        return i < 0 ? s.length() : include ? i + end.length() : i;
    }

    private static void add(List<Statement> out, StringBuilder cur, int line) {
        String s = cur.toString().strip();
        if (!s.isEmpty() && !s.equals("/")) out.add(new Statement(s, line));
        cur.setLength(0);
    }

    /** Lower case, single spaces, string contents removed: safe to search with regular expressions. */
    static String normal(String sql) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') { i = until(sql, "'", i + 1, true) - 1; out.append("''"); }
            else if (c != '"') out.append(Character.isWhitespace(c) ? ' ' : Character.toLowerCase(c));
        }
        return out.toString().replaceAll(" +", " ").replaceAll(" ?([(),]) ?", "$1").replace("(", " (").replace(")", ") ").replaceAll(" +", " ").strip();
    }

    /** Splits on commas that are not inside parentheses. */
    static List<String> list(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0, from = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) { out.add(s.substring(from, i).strip()); from = i + 1; }
        }
        out.add(s.substring(from).strip());
        return out;
    }
}
