package com.sree.swingengine.ops;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.*;

/** Read-only audit of the restricted production runtime role and its effective privileges. */
@Component
public class RuntimeDatabaseAccessAudit {
    private static final Map<String, Set<String>> REQUIRED = Map.of(
            "stocks", Set.of("SELECT"),
            "daily_price", Set.of("SELECT", "INSERT"),
            "daily_indicator", Set.of("SELECT", "INSERT"),
            "paper_journal", Set.of("SELECT", "INSERT", "UPDATE"),
            "paper_signal", Set.of("SELECT", "INSERT", "UPDATE"),
            "paper_trade", Set.of("SELECT", "INSERT", "UPDATE"),
            "paper_portfolio", Set.of("SELECT", "INSERT", "UPDATE"),
            "paper_position", Set.of("SELECT", "INSERT", "UPDATE"),
            "paper_portfolio_ledger", Set.of("SELECT", "INSERT"));

    private final JdbcTemplate jdbc;
    @Value("${spring.datasource.url:}")
    private String jdbcUrl;
    @Value("${spring.datasource.hikari.data-source-properties.sslrootcert:}")
    private String sslRootCertificate;

    public RuntimeDatabaseAccessAudit(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record TableAccess(String name, boolean select, boolean insert, boolean update,
                       boolean delete, boolean truncate) {
        boolean has(String privilege) {
            return switch (privilege) {
                case "SELECT" -> select;
                case "INSERT" -> insert;
                case "UPDATE" -> update;
                default -> false;
            };
        }
        boolean hasAnyPrivilege() { return select || insert || update || delete || truncate; }
    }

    record AccessSnapshot(String currentUser, String database, boolean superuser, boolean createDatabase,
                          boolean createRole, boolean replication, boolean bypassRls,
                          boolean databaseCreate, boolean publicSchemaCreate, List<String> grantedRoles,
                          List<TableAccess> tables) {}

    @Transactional(readOnly = true)
    public List<String> audit() {
        String url = jdbcUrl == null ? "" : jdbcUrl;
        var identity = jdbc.queryForMap("""
                select current_user as current_user, current_database() as database_name,
                       r.rolsuper, r.rolcreatedb, r.rolcreaterole, r.rolreplication, r.rolbypassrls,
                       has_database_privilege(current_user, current_database(), 'CREATE') as database_create,
                       has_schema_privilege(current_user, 'public', 'CREATE') as schema_create
                from pg_roles r where r.rolname = current_user
                """);
        var grantedRoles = jdbc.query("""
                select granted.rolname
                from pg_auth_members membership
                join pg_roles granted on granted.oid = membership.roleid
                where membership.member = (select oid from pg_roles where rolname = current_user)
                order by granted.rolname
                """, (rs, row) -> rs.getString("rolname"));
        var tables = jdbc.query("""
                select c.relname,
                       has_table_privilege(current_user, c.oid, 'SELECT') as can_select,
                       has_table_privilege(current_user, c.oid, 'INSERT') as can_insert,
                       has_table_privilege(current_user, c.oid, 'UPDATE') as can_update,
                       has_table_privilege(current_user, c.oid, 'DELETE') as can_delete,
                       has_table_privilege(current_user, c.oid, 'TRUNCATE') as can_truncate
                from pg_class c join pg_namespace n on n.oid = c.relnamespace
                where n.nspname = 'public' and c.relkind in ('r','p','v','m','f')
                order by c.relname
                """, (rs, row) -> new TableAccess(rs.getString("relname"), rs.getBoolean("can_select"),
                rs.getBoolean("can_insert"), rs.getBoolean("can_update"),
                rs.getBoolean("can_delete"), rs.getBoolean("can_truncate")));
        var snapshot = new AccessSnapshot(
                Objects.toString(identity.get("current_user"), ""),
                Objects.toString(identity.get("database_name"), ""),
                Boolean.TRUE.equals(identity.get("rolsuper")),
                Boolean.TRUE.equals(identity.get("rolcreatedb")),
                Boolean.TRUE.equals(identity.get("rolcreaterole")),
                Boolean.TRUE.equals(identity.get("rolreplication")),
                Boolean.TRUE.equals(identity.get("rolbypassrls")),
                Boolean.TRUE.equals(identity.get("database_create")),
                Boolean.TRUE.equals(identity.get("schema_create")),
                grantedRoles,
                tables);
        return validate(url, sslRootCertificate, snapshot);
    }

    static List<String> validate(String jdbcUrl, String sslRootCertificate, AccessSnapshot snapshot) {
        var findings = new ArrayList<String>();
        if (!isNeonVerifyFullUrl(jdbcUrl)) findings.add("RUNTIME_DATABASE_TARGET_OR_TLS_INVALID");
        if (!"/etc/ssl/certs/ca-certificates.crt".equals(sslRootCertificate))
            findings.add("RUNTIME_DATABASE_CA_BUNDLE_INVALID");
        if (!"swing_paper_runtime".equals(snapshot.currentUser())) findings.add("RUNTIME_DATABASE_ROLE_INVALID");
        if (!"neondb".equals(snapshot.database())) findings.add("RUNTIME_DATABASE_NAME_INVALID");
        if (snapshot.superuser() || snapshot.createDatabase() || snapshot.createRole()
                || snapshot.replication() || snapshot.bypassRls())
            findings.add("RUNTIME_DATABASE_ELEVATED_ROLE");
        if (snapshot.databaseCreate() || snapshot.publicSchemaCreate())
            findings.add("RUNTIME_DATABASE_DDL_PRIVILEGE_PRESENT");
        for (var role : snapshot.grantedRoles())
            findings.add("RUNTIME_DATABASE_ROLE_MEMBERSHIP_PRESENT:" + role);

        var byName = new HashMap<String, TableAccess>();
        snapshot.tables().forEach(table -> byName.put(table.name(), table));
        REQUIRED.forEach((table, privileges) -> {
            var access = byName.get(table);
            if (access == null) findings.add("RUNTIME_DATABASE_REQUIRED_TABLE_MISSING:" + table);
            else for (var privilege : privileges) if (!access.has(privilege))
                findings.add("RUNTIME_DATABASE_REQUIRED_PRIVILEGE_MISSING:" + table + ":" + privilege);
        });
        for (var table : snapshot.tables()) {
            if (protectedDataTable(table.name()) && table.hasAnyPrivilege())
                findings.add("RUNTIME_DATABASE_PROTECTED_DATA_ACCESS:" + table.name());
            if (table.delete() || table.truncate())
                findings.add("RUNTIME_DATABASE_DESTRUCTIVE_PRIVILEGE_PRESENT:" + table.name());
        }
        return List.copyOf(findings);
    }

    private static boolean isNeonVerifyFullUrl(String value) {
        if (value == null || !value.startsWith("jdbc:postgresql://")
                || !value.toLowerCase(Locale.ROOT).contains("sslmode=verify-full")) return false;
        try {
            URI uri = URI.create(value.substring("jdbc:".length()));
            String host = uri.getHost();
            String database = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
            return host != null && host.toLowerCase(Locale.ROOT).endsWith(".neon.tech")
                    && "neondb".equals(database.split("/", 2)[0]);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean protectedDataTable(String name) {
        String normalized = name.toLowerCase(Locale.ROOT);
        return normalized.startsWith("historical_") || normalized.startsWith("research_")
                || normalized.startsWith("nse_free_dev_") || normalized.startsWith("frozen_")
                || normalized.startsWith("universe_eligibility");
    }
}
