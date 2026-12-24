---
name: db-migration
description: How to write a Flyway database migration that is safe during a rolling deployment. Use when adding or changing tables, columns or indexes.
---
Old and new versions of the service run at the same time during a deployment, so every migration must work with both.

- File: `src/main/resources/db/migration/V<next number>__<what_it_does>.sql`. Never edit one that is already on main.
- Add a column as nullable or with a default.
- Rename or remove in separate releases: add the new column, write both, copy the data, switch reads, then drop the old one.
- Create indexes with `CREATE INDEX CONCURRENTLY`, alone in its own migration with a `.conf` file next to it that
  has the same name plus `.conf` and contains `executeInTransaction=false`.
- Do not update a large table in one statement. Use a batched job.

Then run `./mvnw verify`, which applies all migrations to an empty PostgreSQL. In your report, say how to undo the
change and whether it locks a table.
