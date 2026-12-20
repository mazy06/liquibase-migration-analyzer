package liquibaseanalyzer;

import static liquibaseanalyzer.Finding.Severity.*;
import static liquibaseanalyzer.Operation.Flag.*;

import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import liquibaseanalyzer.Changelog.ChangeSet;
import liquibaseanalyzer.Operation.Kind;

/** PostgreSQL rules, applied changeset by changeset in execution order. */
final class Analyzer {
    private final Changelog log;
    private final List<Finding> findings = new ArrayList<>();
    private final Map<String, List<String>> indexes = new HashMap<>();
    private final Set<String> checkedNotNull = new HashSet<>();

    Analyzer(Changelog log) { this.log = log; }

    List<Finding> run() {
        for (ChangeSet c : log.changeSets) for (Operation o : c.operations) {
            if (o.kind() == Kind.CREATE_INDEX || o.kind() == Kind.UNIQUE || o.kind() == Kind.PRIMARY_KEY) indexes.computeIfAbsent(o.table(), k -> new ArrayList<>()).add(columns(o.columns()));
        }
        Set<String> ids = new HashSet<>();
        Map<Object, Set<String>> created = new HashMap<>();
        for (ChangeSet c : log.changeSets) {
            if (!ids.add(c.file + "|" + c.author + "|" + c.id)) add(c, null, "LB014", HIGH, "Identifiant de changeset en double", "Liquibase refuse un changelog où deux changesets ont le même id, le même auteur et le même fichier.", "Donne un id unique à ce changeset.");
            if (!Changelog.postgres(c.dbms)) continue;
            // A table created by the same file is still empty: locks and rewrites cost nothing.
            Set<String> fresh = created.computeIfAbsent(c.file, k -> new HashSet<>());
            Set<String> notValid = new HashSet<>();
            for (Operation o : c.operations) {
                if (o.kind() == Kind.CREATE_TABLE) { fresh.add(o.table()); continue; }
                check(c, o, fresh.contains(o.table()), notValid);
            }
            mixed(c, fresh);
        }
        for (var f : log.orphans) findings.add(new Finding("LB015", LOW, "Changelog jamais inclus", log.name(f), 1, "fichier", "Aucun changelog ne référence ce fichier : Liquibase ne l'exécutera pas.", "Ajoute un include, ou supprime le fichier.", log.name(f)));
        findings.sort(Comparator.comparing(Finding::severity));
        return findings;
    }

    private void check(ChangeSet c, Operation o, boolean fresh, Set<String> notValid) {
        String t = o.table(), col = o.columns();
        switch (o.kind()) {
            case CREATE_INDEX -> {
                if (o.has(CONCURRENT)) concurrent(c, o);
                else if (!fresh) add(c, o, "LB001", HIGH, "Index créé en bloquant les écritures sur " + t, "Sans CONCURRENTLY, PostgreSQL bloque les INSERT, UPDATE et DELETE sur la table jusqu'à la fin de la création de l'index.",
                        "Dans un changeset séparé avec runInTransaction=\"false\" :\nCREATE INDEX CONCURRENTLY " + (o.detail().isBlank() ? "nom_index" : o.detail()) + " ON " + t + " (" + col + ");");
            }
            case DROP_INDEX -> { if (o.has(CONCURRENT)) concurrent(c, o); }
            case ADD_COLUMN -> {
                if (fresh) return;
                if (o.has(VOLATILE_DEFAULT)) add(c, o, "LB004", HIGH, "Ajout de " + t + "." + col + " avec réécriture de la table", "Une valeur calculée pour chaque ligne (serial, UUID aléatoire…) oblige PostgreSQL à réécrire toute la table sous verrou exclusif.",
                        "Ajoute la colonne sans valeur par défaut, définis la valeur par défaut ensuite, puis remplis les anciennes lignes par lots.");
                else if (o.has(NOT_NULL) && !o.has(DEFAULT)) add(c, o, "LB003", HIGH, "Colonne obligatoire sans valeur par défaut : " + t + "." + col, "La migration échoue dès que la table contient une ligne.",
                        "Ajoute une valeur par défaut constante, ou ajoute la colonne nullable, remplis-la, puis rends-la obligatoire.");
            }
            case SET_NOT_NULL -> {
                if (!fresh && !checkedNotNull.contains(t + "." + col)) add(c, o, "LB005", MEDIUM, "NOT NULL ajouté sur " + t + "." + col, "PostgreSQL lit toute la table sous verrou exclusif pour vérifier qu'il n'y a pas de valeur nulle.",
                        "ALTER TABLE " + t + " ADD CONSTRAINT " + col + "_nn CHECK (" + col + " IS NOT NULL) NOT VALID;\nPuis, dans un autre changeset : VALIDATE CONSTRAINT, SET NOT NULL, et suppression de la contrainte (PostgreSQL 12+).");
            }
            case ALTER_TYPE -> {
                if (!fresh && !o.detail().matches("^text\\b(?!.*using).*")) add(c, o, "LB006", o.detail().startsWith("varchar") || o.detail().startsWith("character varying") ? LOW : MEDIUM, "Changement de type de " + t + "." + col, "Selon l'ancien type, PostgreSQL peut réécrire la table et ses index sous verrou exclusif. Agrandir un varchar est sans risque, passer de int à bigint ne l'est pas.",
                        "Si la table est grande : nouvelle colonne, copie par lots, puis bascule.");
            }
            case FOREIGN_KEY -> {
                if (!fresh && !o.has(NOT_VALID)) add(c, o, "LB007", MEDIUM, "Clé étrangère vérifiée sous verrou sur " + t, "L'ajout bloque les écritures sur les deux tables pendant la vérification de toutes les lignes.",
                        "Ajoute la contrainte avec NOT VALID, puis lance VALIDATE CONSTRAINT dans un autre changeset.");
                if (o.has(NOT_VALID)) notValid.add(o.detail());
                if (!indexed(t, col)) add(c, o, "LB013", LOW, "Clé étrangère sans index : " + t + " (" + col + ")", "PostgreSQL n'indexe pas les clés étrangères. Supprimer ou modifier une ligne parente lira toute la table " + t + ".", "Crée un index qui commence par " + col + ".");
            }
            case CHECK -> {
                var m = Pattern.compile("(\\w+) is not null").matcher(o.detail());
                if (m.find()) checkedNotNull.add(t + "." + m.group(1));
                if (o.has(NOT_VALID)) notValid.add(o.detail());
                else if (!fresh) add(c, o, "LB008", MEDIUM, "Contrainte CHECK vérifiée sous verrou sur " + t, "PostgreSQL lit toute la table sous verrou exclusif.", "Ajoute-la avec NOT VALID, puis lance VALIDATE CONSTRAINT dans un autre changeset.");
            }
            case UNIQUE, PRIMARY_KEY -> {
                if (!fresh && !o.has(USING_INDEX)) add(c, o, "LB009", HIGH, "Contrainte unique créée sous verrou exclusif sur " + t, "PostgreSQL construit l'index en bloquant les lectures et les écritures.",
                        "CREATE UNIQUE INDEX CONCURRENTLY nom_index ON " + t + " (" + col + ");\nPuis : ALTER TABLE " + t + " ADD CONSTRAINT nom " + (o.kind() == Kind.UNIQUE ? "UNIQUE" : "PRIMARY KEY") + " USING INDEX nom_index;");
            }
            case VALIDATE -> {
                if (c.transaction && !notValid.isEmpty()) add(c, o, "LB010", MEDIUM, "VALIDATE dans la même transaction que NOT VALID", "Le verrou pris par l'ajout de la contrainte est gardé pendant toute la validation : l'intérêt de NOT VALID est perdu.", "Place VALIDATE CONSTRAINT dans un changeset séparé.");
            }
            case DROP_TABLE, DROP_COLUMN -> {
                if (!fresh) add(c, o, "LB011", MEDIUM, "Suppression de " + t + (col.isEmpty() ? "" : "." + col), "Les données sont perdues, et l'ancienne version de l'application encore en ligne pendant le déploiement échouera.", "Retire d'abord l'usage dans le code, déploie, puis supprime dans une version suivante.");
            }
            case RENAME_TABLE, RENAME_COLUMN -> {
                if (!fresh) add(c, o, "LB012", HIGH, "Renommage de " + t + (col.isEmpty() ? "" : "." + col), "L'ancienne version de l'application encore en ligne pendant le déploiement utilise toujours l'ancien nom.", "Ajoute le nouveau nom, écris dans les deux, migre les données, puis supprime l'ancien. Pour une table, une vue peut garder l'ancien nom.");
            }
            case UPDATE, DELETE -> {
                if (!fresh && !o.has(WHERE)) add(c, o, "LB016", o.kind() == Kind.DELETE ? HIGH : MEDIUM, (o.kind() == Kind.DELETE ? "DELETE" : "UPDATE") + " sans WHERE sur " + t, "Toutes les lignes sont verrouillées jusqu'à la fin de la transaction.", "Ajoute un WHERE, et traite les grandes tables par lots.");
            }
            case TRUNCATE -> { if (!fresh) add(c, o, "LB017", HIGH, "TRUNCATE sur " + t, "Toutes les données de la table sont supprimées sous verrou exclusif.", "Vérifie que c'est voulu, puis ignore la règle avec un commentaire lint-ignore LB017."); }
            default -> { }
        }
    }

    private void concurrent(ChangeSet c, Operation o) {
        if (o.has(IN_BLOCK)) add(c, o, "LB002", HIGH, "CONCURRENTLY dans un bloc DO", "Un bloc DO s'exécute toujours dans une transaction, et PostgreSQL y refuse CONCURRENTLY : la migration échouera.", "Écris l'instruction seule, hors du bloc, dans un changeset avec runInTransaction=\"false\".");
        else if (c.transaction) add(c, o, "LB002", HIGH, "CONCURRENTLY dans une transaction", "PostgreSQL refuse CONCURRENTLY dans une transaction, et Liquibase en ouvre une par défaut : la migration échouera.", "Ajoute runInTransaction=\"false\" au changeset (runInTransaction:false en SQL).");
    }

    /** A long backfill after a DDL keeps the DDL's exclusive lock. */
    private void mixed(ChangeSet c, Set<String> fresh) {
        if (!c.transaction) return;
        Set<String> locked = new HashSet<>();
        Set<Kind> ddl = EnumSet.of(Kind.ADD_COLUMN, Kind.DROP_COLUMN, Kind.ALTER_TYPE, Kind.SET_NOT_NULL, Kind.RENAME_COLUMN, Kind.CHECK, Kind.UNIQUE, Kind.PRIMARY_KEY);
        for (Operation o : c.operations) {
            if (ddl.contains(o.kind()) && !fresh.contains(o.table())) locked.add(o.table());
            if (o.kind() == Kind.UPDATE && locked.remove(o.table())) add(c, o, "LB018", MEDIUM, "Structure et données modifiées ensemble sur " + o.table(), "Le verrou exclusif pris par ALTER TABLE est gardé pendant toute la mise à jour des lignes : même les lectures attendent.", "Sépare la modification de structure et la reprise de données en deux changesets.");
        }
    }

    private boolean indexed(String table, String columns) {
        String want = columns(columns);
        return want.isEmpty() || indexes.getOrDefault(table, List.of()).stream().anyMatch(i -> i.equals(want) || i.startsWith(want + ","));
    }

    private static String columns(String s) { return String.join(",", Sql.list(s).stream().map(x -> x.strip().split(" ")[0]).toList()); }

    private void add(ChangeSet c, Operation o, String rule, Finding.Severity severity, String title, String why, String fix) {
        if (c.ignored.contains(rule)) return;
        findings.add(new Finding(rule, severity, title, log.name(c.file), o == null ? c.line : o.line(), "changeset " + c.author + ":" + c.id, why, fix, o == null ? c.author + ":" + c.id : o.code()));
    }

    static List<Finding> keep(List<Finding> all, Predicate<Finding> p) { return all.stream().filter(p).toList(); }
}
