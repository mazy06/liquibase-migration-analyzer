package liquibaseanalyzer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

/** Writes findings as text, HTML, JSON or GitHub annotations. */
final class Report {
    private Report() {}

    static String render(String format, String title, String summary, List<Finding> findings) throws IOException {
        return switch (format) {
            case "text" -> text(summary, findings);
            case "html" -> html(title, summary, findings);
            case "json" -> json(findings);
            case "github" -> github(findings);
            default -> throw new IllegalArgumentException("Format inconnu : " + format + " (text, html, json ou github)");
        };
    }

    private static String text(String summary, List<Finding> findings) {
        StringBuilder out = new StringBuilder();
        for (Finding f : findings) {
            out.append(f.severity().label.toUpperCase(Locale.ROOT)).append("  ").append(f.rule()).append("  ").append(f.title()).append('\n')
               .append("  ").append(f.file()).append(':').append(f.line()).append("  (").append(f.where()).append(")\n")
               .append("  Pourquoi : ").append(f.why()).append('\n')
               .append("  Solution : ").append(f.fix().replace("\n", "\n             ")).append("\n\n");
        }
        return out.append(summary).append('\n').append(counts(findings)).append('\n').toString();
    }

    static String count(long n, String one, String many) { return n + " " + (n == 1 ? one : many); }

    static String counts(List<Finding> findings) {
        if (findings.isEmpty()) return "Aucun problème trouvé.";
        return Arrays.stream(Finding.Severity.values()).map(s -> s.label + " : " + findings.stream().filter(f -> f.severity() == s).count()).collect(Collectors.joining("   "));
    }

    private static String json(List<Finding> findings) {
        return findings.stream().map(f -> "  {\"rule\":" + quote(f.rule()) + ",\"severity\":" + quote(f.severity().name()) + ",\"title\":" + quote(f.title())
                + ",\"file\":" + quote(f.file()) + ",\"line\":" + f.line() + ",\"where\":" + quote(f.where()) + ",\"why\":" + quote(f.why()) + ",\"fix\":" + quote(f.fix())
                + ",\"code\":" + quote(f.code()) + "}").collect(Collectors.joining(",\n", "[\n", "\n]\n"));
    }

    static String quote(String s) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c == '\n') out.append("\\n");
            else if (c < 32) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append('"').toString();
    }

    private static String github(List<Finding> findings) {
        return findings.stream().map(f -> "::" + (f.severity() == Finding.Severity.HIGH ? "error" : "warning") + " file=" + property(f.file()) + ",line=" + f.line()
                + ",title=" + property(f.rule() + " " + f.title()) + "::" + data(f.why() + "\n" + f.fix())).collect(Collectors.joining("\n", "", "\n"));
    }

    private static String data(String s) { return s.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A"); }
    private static String property(String s) { return data(s).replace(":", "%3A").replace(",", "%2C"); }

    private static String html(String title, String summary, List<Finding> findings) throws IOException {
        String page;
        try (InputStream in = Report.class.getResourceAsStream("/report.html")) { page = new String(in.readAllBytes(), StandardCharsets.UTF_8); }
        StringBuilder cards = new StringBuilder(), filters = new StringBuilder();
        for (Finding.Severity s : Finding.Severity.values()) {
            long n = findings.stream().filter(f -> f.severity() == s).count();
            filters.append("<button type=\"button\" aria-pressed=\"true\" data-level=\"").append(s.name()).append("\"><b>").append(n).append("</b> ").append(s.label).append("</button>");
        }
        for (Finding f : findings) {
            cards.append("<article data-level=\"").append(f.severity().name()).append("\"><header><span class=\"level\">").append(f.severity().label).append("</span><h2>").append(esc(f.title()))
                 .append("</h2><code class=\"rule\">").append(esc(f.rule())).append("</code></header><p class=\"place\">").append(esc(f.file())).append(':').append(f.line()).append(" · ").append(esc(f.where()))
                 .append("</p><pre>").append(esc(f.code())).append("</pre><dl><dt>Pourquoi</dt><dd>").append(esc(f.why())).append("</dd><dt>Solution</dt><dd class=\"fix\">").append(esc(f.fix())).append("</dd></dl></article>\n");
        }
        return page.replace("{{title}}", esc(title)).replace("{{summary}}", esc(summary)).replace("{{filters}}", filters).replace("{{cards}}", cards);
    }

    private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;"); }
}
