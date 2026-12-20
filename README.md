<div align="center">

<img src="docs/icon.svg" alt="" width="96">

# Liquibase Migration Analyzer

**Repère les migrations Liquibase qui vont bloquer ta base PostgreSQL, échouer ou casser un déploiement, avant de les lancer.**

[Installation](#installation) · [Utilisation](#utilisation) · [Règles](#règles) · [Limites](#limites)

[![build](https://github.com/mazy06/liquibase-migration-analyzer/actions/workflows/build.yml/badge.svg)](https://github.com/mazy06/liquibase-migration-analyzer/actions/workflows/build.yml)
[![version](https://img.shields.io/github/v/release/mazy06/liquibase-migration-analyzer?label=version)](https://github.com/mazy06/liquibase-migration-analyzer/releases/latest)
![Java 17+](https://img.shields.io/badge/Java-17%2B-orange)
![PostgreSQL](https://img.shields.io/badge/base-PostgreSQL-336791)
![macOS · Windows · Linux](https://img.shields.io/badge/macOS%20%C2%B7%20Windows%20%C2%B7%20Linux-lightgrey)
[![Licence MIT](https://img.shields.io/badge/licence-MIT-lightgrey)](LICENSE)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/rapport-sombre.png">
  <img src="docs/rapport-clair.png" alt="Rapport listant les migrations risquées avec leur explication et leur solution" width="850">
</picture>

[Application de bureau](https://github.com/mazy06/liquibase-migration-analyzer/releases/tag/desktop-1.1.0) · [Code signing policy](CODE_SIGNING.md)

</div>

## Pourquoi

Une migration passe en une seconde sur ta machine, puis bloque la production dix minutes : un index créé sans `CONCURRENTLY`, une colonne obligatoire sans valeur par défaut, un renommage pendant que l'ancienne version tourne encore.

L'analyseur lit tes changelogs sans se connecter à la base. Pour chaque problème, il donne la ligne, la raison et la correction.

## Fonctionnalités

- **Tous les formats** : SQL, XML, YAML et JSON, avec `include`, `includeAll` et `sqlFile`.
- **Blocs `DO $$ … $$`** : les instructions qu'ils exécutent sont vérifiées une par une, à la bonne ligne.
- **Paramètres `${…}`** remplacés par leur valeur, lue dans les balises `property`, dans `liquibase.properties` ou donnée avec `--param`.
- **Peu de fausses alertes** : une table créée dans le même fichier est vide, donc ses index et contraintes ne sont pas signalés.
- **Seulement tes changements** : `--since main` ignore l'historique déjà en production.
- **Rapport HTML** clair ou sombre, avec filtres.

## Installation

Il faut Java 17 ou plus. Télécharge `liquibase-migration-analyzer.jar` depuis la [dernière version](https://github.com/mazy06/liquibase-migration-analyzer/releases/latest), ou en ligne de commande :

```bash
curl -LO https://github.com/mazy06/liquibase-migration-analyzer/releases/latest/download/liquibase-migration-analyzer.jar
```

Ce fichier fonctionne seul, sur macOS, Windows et Linux.

## Utilisation

```bash
java -jar liquibase-migration-analyzer.jar ~/mon-projet
```

Pour essayer tout de suite, le dossier `examples` contient un changelog volontairement risqué :

```bash
java -jar liquibase-migration-analyzer.jar examples --format html --output rapport.html
```

| Option | Effet |
|---|---|
| `--since REF` | N'affiche que les fichiers modifiés depuis une branche ou un commit Git |
| `--format F` | `text` (par défaut), `html`, `json` ou `github` |
| `--output FICHIER` | Écrit le rapport dans un fichier |
| `--fail-on N` | Code de sortie 1 à partir de `high` (par défaut), `medium`, `low`, ou `never` |
| `--ignore REGLES` | Règles à ignorer, séparées par des virgules |
| `--param NOM=VALEUR` | Valeur d'un paramètre `${NOM}`, à répéter si besoin |

### Dans GitHub Actions

Avec `--format github`, les problèmes apparaissent directement sur les lignes de la pull request.

```yaml
- uses: actions/checkout@v4
  with:
    fetch-depth: 0
- run: curl -sSLO https://github.com/mazy06/liquibase-migration-analyzer/releases/latest/download/liquibase-migration-analyzer.jar
- run: java -jar liquibase-migration-analyzer.jar . --since origin/main --format github
```

### Ignorer une règle

Ajoute un commentaire dans le changeset :

```sql
--changeset moi:42
-- lint-ignore LB001 : la table est toujours petite
CREATE INDEX idx_country_code ON country (code);
```

## Règles

| Règle | Niveau | Problème |
|---|---|---|
| LB001 | Élevé | Index créé sans `CONCURRENTLY` : les écritures attendent |
| LB002 | Élevé | `CONCURRENTLY` dans une transaction ou un bloc `DO` : la migration échoue |
| LB003 | Élevé | Colonne `NOT NULL` sans valeur par défaut |
| LB004 | Élevé | Colonne dont l'ajout réécrit toute la table |
| LB005 | Moyen | `SET NOT NULL` sans contrainte `CHECK` préparée |
| LB006 | Moyen, faible pour un `varchar` | Changement de type |
| LB007 | Moyen | Clé étrangère sans `NOT VALID` |
| LB008 | Moyen | Contrainte `CHECK` sans `NOT VALID` |
| LB009 | Élevé | Contrainte unique ou clé primaire sans `USING INDEX` |
| LB010 | Moyen | `VALIDATE` dans la même transaction que `NOT VALID` |
| LB011 | Moyen | Suppression de table ou de colonne |
| LB012 | Élevé | Renommage de table ou de colonne |
| LB013 | Faible | Clé étrangère sans index |
| LB014 | Élevé | Identifiant de changeset en double |
| LB015 | Faible | Fichier SQL jamais inclus |
| LB016 | Élevé ou moyen | `DELETE` ou `UPDATE` sans `WHERE` |
| LB017 | Élevé | `TRUNCATE` |
| LB018 | Moyen | Structure et données modifiées dans la même transaction |

## Limites

- Les règles concernent PostgreSQL. Les changesets réservés à une autre base sont ignorés.
- L'outil ne connaît pas la taille de tes tables : sur une petite table, beaucoup d'alertes sont sans gravité.
- Le contenu des fonctions et le SQL construit par morceaux (`EXECUTE format(…)`) ne sont pas analysés.
- Un paramètre `${…}` dont la valeur est inconnue est signalé, puis remplacé par son nom.

## Développement

```bash
mvn package
```

Le résultat est `target/liquibase-migration-analyzer.jar`.

## Licence

[MIT](LICENSE)
