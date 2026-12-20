package liquibaseanalyzer;

/** One problem: what it is, why it matters and what to write instead. */
public record Finding(String rule, Severity severity, String title, String file, int line, String where, String why, String fix, String code) {
    public enum Severity {
        HIGH("Élevé"), MEDIUM("Moyen"), LOW("Faible");

        public final String label;
        Severity(String label) { this.label = label; }
    }
}
