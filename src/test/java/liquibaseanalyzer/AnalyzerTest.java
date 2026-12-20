package liquibaseanalyzer;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnalyzerTest {
    @TempDir Path dir;

    private Path write(String name, String content) throws IOException {
        Path p = dir.resolve(name);
        Files.createDirectories(p.getParent());
        return Files.writeString(p, content);
    }

    private List<Finding> analyze() throws IOException { return new Analyzer(new Changelog(dir)).run(); }

    /** Rules found for SQL run against tables that already exist. */
    private List<String> rules(String sql) throws IOException { return rules("", sql); }

    private List<String> rules(String attributes, String sql) throws IOException {
        write("c.sql", "--liquibase formatted sql\n--changeset me:1 " + attributes + "\n" + sql + "\n");
        return analyze().stream().map(Finding::rule).sorted().toList();
    }

    @Test void indexes() throws IOException {
        assertEquals(List.of("LB001"), rules("CREATE INDEX i ON orders(a);"));
        assertEquals(List.of("LB001"), rules("create unique index if not exists i on public.\"orders\" using btree (lower(a), b desc) where a is not null;"));
        assertEquals(List.of("LB002"), rules("CREATE INDEX CONCURRENTLY i ON orders(a);"));
        assertEquals(List.of(), rules("runInTransaction:false", "CREATE INDEX CONCURRENTLY i ON orders(a);"));
        assertEquals(List.of(), rules("CREATE TABLE orders(a int);\nCREATE INDEX i ON orders(a);"));
    }

    @Test void columns() throws IOException {
        assertEquals(List.of("LB003"), rules("ALTER TABLE orders ADD COLUMN a int NOT NULL;"));
        assertEquals(List.of(), rules("ALTER TABLE orders ADD COLUMN a int NOT NULL DEFAULT 0, ADD b numeric(10,2);"));
        assertEquals(List.of("LB004"), rules("ALTER TABLE orders ADD a uuid DEFAULT gen_random_uuid();"));
        assertEquals(List.of(), rules("ALTER TABLE orders ADD a timestamp DEFAULT now();"));
        assertEquals(List.of("LB006"), rules("ALTER TABLE orders ALTER COLUMN a TYPE bigint;"));
        assertEquals(List.of(), rules("ALTER TABLE orders ALTER COLUMN a TYPE text;"));
        assertEquals(List.of("LB011"), rules("ALTER TABLE orders DROP COLUMN a;"));
        assertEquals(List.of(), rules("ALTER TABLE orders DROP CONSTRAINT a;"));
        assertEquals(List.of("LB012"), rules("ALTER TABLE orders RENAME COLUMN a TO b;"));
        assertEquals(List.of(), rules("ALTER TABLE orders RENAME CONSTRAINT a TO b;"));
    }

    @Test void constraints() throws IOException {
        assertEquals(List.of("LB007", "LB013"), rules("ALTER TABLE orders ADD CONSTRAINT f FOREIGN KEY (customer_id) REFERENCES customer(id);"));
        assertEquals(List.of("LB013"), rules("ALTER TABLE orders ADD CONSTRAINT f FOREIGN KEY (customer_id) REFERENCES customer(id) NOT VALID;"));
        assertEquals(List.of("LB008"), rules("ALTER TABLE orders ADD CONSTRAINT k CHECK (a IN ('x;y', 'z'));"));
        assertEquals(List.of("LB009"), rules("ALTER TABLE orders ADD CONSTRAINT u UNIQUE (a, b);"));
        assertEquals(List.of(), rules("ALTER TABLE orders ADD CONSTRAINT u UNIQUE USING INDEX i;"));
        assertEquals(List.of("LB010"), rules("ALTER TABLE orders ADD CONSTRAINT k CHECK (a > 0) NOT VALID;\nALTER TABLE orders VALIDATE CONSTRAINT k;"));
    }

    @Test void safeNotNullIsAccepted() throws IOException {
        assertEquals(List.of("LB005"), rules("ALTER TABLE orders ALTER COLUMN a SET NOT NULL;"));
        assertEquals(List.of(), rules("ALTER TABLE orders ADD CONSTRAINT n CHECK (a IS NOT NULL) NOT VALID;\n--changeset me:2\nALTER TABLE orders VALIDATE CONSTRAINT n;\n--changeset me:3\nALTER TABLE orders ALTER COLUMN a SET NOT NULL;"));
    }

    @Test void data() throws IOException {
        assertEquals(List.of("LB016"), rules("DELETE FROM orders;"));
        assertEquals(List.of(), rules("UPDATE orders SET a = 1 WHERE a IS NULL;"));
        assertEquals(List.of("LB017"), rules("TRUNCATE orders;"));
        assertEquals(List.of("LB018"), rules("ALTER TABLE orders ADD a int;\nUPDATE orders SET a = 1 WHERE b = 2;"));
    }

    @Test void sqlIsReadSafely() throws IOException {
        assertEquals(List.of(), rules("INSERT INTO t VALUES ('DROP TABLE orders; TRUNCATE orders');\n-- DROP TABLE orders;\n/* TRUNCATE orders; */\nCREATE FUNCTION f() RETURNS void AS $$ BEGIN DELETE FROM orders; END $$ LANGUAGE plpgsql;"));
    }

    @Test void statementsOfADoBlockAreChecked() throws IOException {
        write("c.sql", """
            --liquibase formatted sql
            --changeset me:1
            DO $$
            DECLARE
              r record;
              n int := 0;
            BEGIN
              IF NOT EXISTS (SELECT 1 FROM pg_class WHERE relname = 'i') THEN
                CREATE INDEX i ON orders(a);
              ELSIF n > 1 THEN
                n := 2;
              ELSE
                DELETE FROM orders;
              END IF;
              FOR r IN SELECT * FROM customer LOOP
                EXECUTE 'ALTER TABLE orders ADD COLUMN b int NOT NULL';
                UPDATE orders SET a = r.a WHERE id = r.id;
              END LOOP;
              EXECUTE format('TRUNCATE %I', 'x');
            EXCEPTION WHEN others THEN
              DROP TABLE old;
            END $$;
            """);
        assertEquals(List.of("LB001:9", "LB003:16", "LB011:21", "LB016:13", "LB018:17"), analyze().stream().map(f -> f.rule() + ":" + f.line()).sorted().toList());
        assertEquals(List.of("LB002"), rules("runInTransaction:false", "DO LANGUAGE plpgsql $x$ BEGIN CREATE INDEX CONCURRENTLY i ON orders(a); END $x$;"));
    }

    @Test void parametersAreReplaced() throws IOException {
        Path xml = write("a.xml", """
            <databaseChangeLog>
              <property name="t" value="orders"/><property name="t" value="second"/>
              <property name="other" value="no" dbms="mysql"/><property name="dir" value="more"/>
              <include file="${dir}/b.sql"/>
              <changeSet id="1" author="me"><createIndex tableName="${t}" indexName="i"><column name="a"/></createIndex><sql>DROP TABLE ${schema}.${other}</sql></changeSet>
            </databaseChangeLog>
            """);
        write("more/b.sql", "--liquibase formatted sql\n--property name:col value:total\n--changeset me:1\nALTER TABLE ${t} DROP COLUMN ${col};\n");
        Changelog log = new Changelog(dir);
        assertEquals(List.of("Suppression de orders.total", "Suppression de schema.other", "Index créé en bloquant les écritures sur orders").stream().sorted().toList(), new Analyzer(log).run().stream().map(Finding::title).sorted().toList());
        assertEquals(2, log.warnings.size(), log.warnings.toString());
        assertEquals(List.of(), new Changelog(dir, Map.of("schema", "s", "other", "x")).warnings);
        write("liquibase.properties", "url=x\nparameter.schema=app\nparameter.other=old\n");
        assertTrue(new Analyzer(new Changelog(dir)).run().stream().anyMatch(f -> f.title().equals("Suppression de app.old")));
        assertEquals(1, new Changelog(xml).warnings.stream().filter(w -> w.contains("schema")).count());
    }

    @Test void linesAndIgnore() throws IOException {
        write("c.sql", "--liquibase formatted sql\n--changeset me:1\nSELECT 1;\n\n/* a\nb */\nCREATE INDEX i ON orders(a);\n--changeset me:2\n-- lint-ignore LB001\nCREATE INDEX j ON orders(b);\n");
        List<Finding> f = analyze();
        assertEquals(1, f.size());
        assertEquals(7, f.get(0).line());
    }

    @Test void xmlYamlAndJsonSeeTheSameProblems() throws IOException {
        String xml = """
            <?xml version="1.0"?>
            <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog">
              <changeSet id="1" author="me">
                <createIndex tableName="orders" indexName="i"><column name="a"/></createIndex>
                <addColumn tableName="orders"><column name="b" type="int"><constraints nullable="false"/></column></addColumn>
                <sql>DROP TABLE customer;</sql>
              </changeSet>
            </databaseChangeLog>
            """;
        String yaml = """
            databaseChangeLog:
              - changeSet:
                  id: 1
                  author: me
                  changes:
                    - createIndex:
                        tableName: orders
                        indexName: i
                        columns:
                          - column:
                              name: a
                    - addColumn:
                        tableName: orders
                        columns:
                          - column:
                              name: b
                              type: int
                              constraints:
                                nullable: false
                    - sql:
                        sql: DROP TABLE customer;
            """;
        String json = "{\"databaseChangeLog\":[{\"changeSet\":{\"id\":\"1\",\"author\":\"me\",\"changes\":[{\"createIndex\":{\"tableName\":\"orders\",\"indexName\":\"i\",\"columns\":[{\"column\":{\"name\":\"a\"}}]}},{\"addColumn\":{\"tableName\":\"orders\",\"columns\":[{\"column\":{\"name\":\"b\",\"type\":\"int\",\"constraints\":{\"nullable\":false}}}]}},{\"sql\":{\"sql\":\"DROP TABLE customer;\"}}]}}]}";
        for (String[] f : new String[][] {{"a.xml", xml}, {"a.yaml", yaml}, {"a.json", json}}) {
            Path p = write(f[0], f[1]);
            assertEquals(List.of("LB001", "LB003", "LB011"), analyze().stream().map(Finding::rule).sorted().toList(), f[0]);
            Files.delete(p);
        }
    }

    @Test void followsIncludesAndFindsOrphans() throws IOException {
        write("src/main/resources/db/master.yaml", "databaseChangeLog:\n  - include:\n      file: db/one.sql\n  - includeAll:\n      path: db/all\n  - include:\n      file: db/missing.sql\n");
        write("src/main/resources/db/one.sql", "--liquibase formatted sql\n--changeset me:1\nSELECT 1;\n");
        write("src/main/resources/db/all/two.sql", "--liquibase formatted sql\n--changeset me:1\nSELECT 1;\n");
        write("src/main/resources/db/forgotten.sql", "--liquibase formatted sql\n--changeset me:1\nSELECT 1;\n");
        Changelog log = new Changelog(dir);
        assertEquals(1, log.warnings.size());
        List<Finding> f = new Analyzer(log).run();
        assertEquals(List.of("LB015"), f.stream().map(Finding::rule).toList());
        assertTrue(f.get(0).file().endsWith("forgotten.sql"));
    }

    @Test void nothingIsReadOutsideTheProject() throws IOException {
        Path project = Files.createDirectories(dir.resolve("inside/project"));
        Files.writeString(dir.resolve("inside/secret.properties"), "name=leaked");
        Files.writeString(dir.resolve("inside/other.sql"), "drop table leaked;");
        Files.createDirectories(project.resolve(".git"));
        Files.writeString(project.resolve("log.xml"), "<databaseChangeLog><property file=\"../secret.properties\" relativeToChangelogFile=\"true\"/><changeSet id=\"1\" author=\"a\"><sqlFile path=\"../other.sql\" relativeToChangelogFile=\"true\"/><dropTable tableName=\"${name}\"/></changeSet></databaseChangeLog>");
        for (Path start : List.of(project, project.resolve("log.xml"))) {
            Changelog log = new Changelog(start);
            assertTrue(log.changeSets.stream().flatMap(c -> c.operations.stream()).noneMatch(o -> o.table().contains("leaked")));
            assertTrue(log.warnings.stream().filter(w -> w.startsWith("Introuvable")).count() >= 2);
        }
    }

    @Test void otherDatabasesAndDuplicates() throws IOException {
        assertEquals(List.of(), rules("dbms:mysql", "CREATE INDEX i ON orders(a);"));
        assertEquals(List.of("LB014"), rules("SELECT 1;\n--changeset me:1\nSELECT 2;"));
    }

    @Test void formatsAndExitCodes() throws IOException {
        rules("CREATE INDEX i ON orders(a);");
        for (String format : List.of("text", "html", "json", "github")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            assertEquals(1, Main.run(new String[] {dir.toString(), "--format", format}, new PrintStream(out, true, StandardCharsets.UTF_8), System.err));
            assertTrue(out.toString(StandardCharsets.UTF_8).contains("LB001"), format);
            assertFalse(out.toString(StandardCharsets.UTF_8).contains("{{"), format);
        }
        PrintStream none = new PrintStream(OutputStream.nullOutputStream());
        assertEquals(0, Main.run(new String[] {dir.toString(), "--fail-on", "never"}, none, none));
        assertEquals(0, Main.run(new String[] {dir.toString(), "--ignore", "LB001"}, none, none));
        assertEquals(2, Main.run(new String[] {dir.resolve("missing").toString()}, none, none));
    }
}
