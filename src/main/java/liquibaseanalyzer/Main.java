package liquibaseanalyzer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

public final class Main {
    private static final String HELP = """
        Liquibase Migration Analyzer : repère les migrations risquées pour PostgreSQL.

          java -jar liquibase-migration-analyzer.jar [PROJET | CHANGELOG] [options]

        --since REF      n'affiche que les fichiers modifiés depuis cette branche ou ce commit Git
        --format F       text (par défaut), html, json ou github
        --output FICHIER écrit le rapport dans un fichier
        --fail-on N      code de sortie 1 à partir de high (par défaut), medium, low, ou never
        --ignore REGLES  règles à ignorer, séparées par des virgules
        --param NOM=VAL  valeur d'un paramètre ${NOM}, autant de fois que nécessaire

        Pour ignorer une règle sur un changeset, ajoute un commentaire : lint-ignore LB001
        """;

    public static void main(String[] args) {
        System.exit(run(args, new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8), new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8)));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        try {
            String path = ".", format = "text", output = null, since = null, failOn = "high";
            Set<String> ignore = Set.of();
            Map<String, String> parameters = new HashMap<>();
            for (int i = 0; i < args.length; i++) {
                if (args[i].matches("-h|--help")) { out.print(HELP); return 0; }
                if (!args[i].startsWith("--")) { path = args[i]; continue; }
                if (i + 1 == args.length) throw new IllegalArgumentException("Valeur manquante après " + args[i]);
                String v = args[++i];
                switch (args[i - 1]) {
                    case "--format" -> format = v;
                    case "--output" -> output = v;
                    case "--since" -> since = v;
                    case "--fail-on" -> failOn = v.toLowerCase(Locale.ROOT);
                    case "--ignore" -> ignore = Set.of(v.split("\\s*,\\s*"));
                    case "--param" -> { int eq = v.indexOf('='); if (eq < 1) throw new IllegalArgumentException("--param attend NOM=VALEUR"); parameters.put(v.substring(0, eq), v.substring(eq + 1)); }
                    default -> throw new IllegalArgumentException("Option inconnue : " + args[i - 1]);
                }
            }
            if (!failOn.matches("high|medium|low|never")) throw new IllegalArgumentException("--fail-on attend high, medium, low ou never");
            Changelog log = new Changelog(Path.of(path), parameters);
            if (log.changeSets.isEmpty()) throw new IllegalArgumentException("Aucun changeset Liquibase trouvé dans " + path);
            Set<String> skipped = ignore;
            List<Finding> findings = Analyzer.keep(new Analyzer(log).run(), f -> !skipped.contains(f.rule()));
            if (since != null) { Set<String> changed = changed(Path.of(path), since); findings = Analyzer.keep(findings, f -> changed.stream().anyMatch(c -> c.equals(f.file()) || c.endsWith("/" + f.file()))); }
            log.warnings.forEach(w -> err.println("Attention : " + w));
            String report = Report.render(format, "Analyse des migrations Liquibase", Report.count(log.changeSets.size(), "changeset lu", "changesets lus") + " dans " + Report.count(log.files, "fichier", "fichiers") + (since == null ? "" : ", modifiés depuis " + since), findings);
            if (output == null) out.print(report);
            else { Files.writeString(Path.of(output), report); out.println("Rapport : " + output + "\n" + Report.counts(findings)); }
            if (failOn.equals("never")) return 0;
            int limit = Finding.Severity.valueOf(failOn.toUpperCase(Locale.ROOT)).ordinal();
            return findings.stream().anyMatch(f -> f.severity().ordinal() <= limit) ? 1 : 0;
        } catch (IOException | RuntimeException e) {
            err.println("Erreur : " + (e instanceof NoSuchFileException ? "introuvable : " : "") + e.getMessage());
            return 2;
        }
    }

    private static Set<String> changed(Path path, String ref) throws IOException {
        if (ref.startsWith("-")) throw new IllegalArgumentException("Référence Git invalide : " + ref);
        File dir = (Files.isDirectory(path) ? path : path.toAbsolutePath().getParent()).toFile();
        Set<String> all = new HashSet<>(git(dir, "diff", "--name-only", "--diff-filter=d", ref, "--"));
        all.addAll(git(dir, "ls-files", "--others", "--exclude-standard", "--full-name"));
        return all;
    }

    private static Set<String> git(File dir, String... args) throws IOException {
        List<String> cmd = new ArrayList<>(List.of("git", "-c", "core.quotePath=false"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir).redirectErrorStream(true).start();
        String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try { if (p.waitFor() != 0) throw new IOException("git : " + s.strip()); } catch (InterruptedException e) { throw new IOException(e); }
        return s.lines().filter(l -> !l.isBlank()).collect(Collectors.toSet());
    }
}
