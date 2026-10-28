# Read-only Neon connection check

The manual workflow offers `verify-neon-connection`. It uses the existing
`PAPER_BOOTSTRAP_DB_URL`, `PAPER_BOOTSTRAP_DB_USERNAME`, and
`PAPER_BOOTSTRAP_DB_PASSWORD` Actions secrets. It requires a Neon host,
the `neondb` database, and `sslmode=require`, then opens a read-only JDBC
connection and queries only the current database name, current-session TLS
state, and `pg_database_size(current_database())`.

It does not start Spring or Hibernate, execute DDL/DML, initialize tables,
load market data, or run paper trading. Output excludes connection URL,
username, and password. The reported size is this database's logical size;
it is not a billable/project-wide storage measurement.

PostgreSQL does not expose the Neon branch's human-readable name through a
standard session query. The run prints only the endpoint host so the operator
can compare it with the production branch's Connect details in Neon Console.
The check must not be treated as proof of the `production` branch until that
host matches the Console.

Run the operation manually from `main` or `build-with-ai`. Other operations
remain restricted to `build-with-ai`; the workflow has no schedule trigger
and the paper workflow remains manual-only.
