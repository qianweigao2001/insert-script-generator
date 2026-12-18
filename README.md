# Insert Script Generator

A DataGrip plugin that turns a plain `INSERT` statement into a
`SELECT CONCAT(...)` script which generates idempotent
`INSERT ... SELECT ... WHERE NOT EXISTS` statements (or `UPDATE`s)
for moving configuration / mapping data between databases safely.

## Features

- Left tool window: paste an INSERT, check de-duplication keys, generate in place
- Generate idempotent INSERT, UPDATE, or both
- Remembers checked keys per table
- Handles schema-qualified and backtick-quoted table names, NULL values,
  and audit fields (`create_user` / `update_user` -> `-1`,
  `create_time` / `update_time` -> `NOW()`)
- Editor right-click entry (Ctrl+Alt+I) and Tools menu dialog (Ctrl+Alt+Shift+I)

## Usage

1. Open the **Insert Script Generator** tool window on the left sidebar
2. Paste a single-row `INSERT INTO ... VALUES (...)` statement and click Parse
3. Check the de-duplication key columns, pick INSERT / UPDATE / both
4. Adjust the outer filter condition if needed, click Generate
5. Run the generated script on the source database, then run its output
   on the target database

## Build

Requires JDK 17+ and Gradle 8.10.2+.

```bash
gradle buildPlugin
```

The plugin zip is produced under `build/distributions/`.

## License

Apache License 2.0
