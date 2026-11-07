package com.sree.swingengine.ops;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RuntimeDatabaseAccessAuditTest {
    private static final Map<String, Set<String>> REQUIRED = Map.of(
            "stocks", Set.of("SELECT"), "daily_price", Set.of("SELECT", "INSERT"),
            "daily_indicator", Set.of("SELECT", "INSERT"),
            "paper_journal", Set.of("SELECT", "INSERT", "UPDATE"),
            "paper_signal", Set.of("SELECT", "INSERT", "UPDATE"),
            "paper_trade", Set.of("SELECT", "INSERT", "UPDATE"),
            "paper_portfolio", Set.of("SELECT", "INSERT", "UPDATE"),
            "paper_position", Set.of("SELECT", "INSERT", "UPDATE"),
            "paper_portfolio_ledger", Set.of("SELECT", "INSERT"));

    private RuntimeDatabaseAccessAudit.AccessSnapshot snapshot(String currentUser, List<String> grantedRoles,
                                                               List<RuntimeDatabaseAccessAudit.TableAccess> tables,
                                                               Set<String> operationalSequences,
                                                               List<RuntimeDatabaseAccessAudit.SequenceAccess> sequences) {
        return new RuntimeDatabaseAccessAudit.AccessSnapshot(currentUser, "neondb",
                true, false, false, false, false, false, false, false, false,
                grantedRoles, tables, operationalSequences, sequences);
    }

    private RuntimeDatabaseAccessAudit.AccessSnapshot snapshot(List<String> grantedRoles,
                                                               List<RuntimeDatabaseAccessAudit.TableAccess> tables) {
        return snapshot("swing_paper_runtime_limited", grantedRoles, tables, Set.of(), List.of());
    }

    private List<RuntimeDatabaseAccessAudit.TableAccess> minimumTableAccess() {
        return REQUIRED.entrySet().stream().map(e -> new RuntimeDatabaseAccessAudit.TableAccess(
                e.getKey(), e.getValue().contains("SELECT"), e.getValue().contains("INSERT"),
                e.getValue().contains("UPDATE"), false, false, false, false)).toList();
    }

    private List<String> validate(RuntimeDatabaseAccessAudit.AccessSnapshot snapshot) {
        return RuntimeDatabaseAccessAudit.validate(
                "jdbc:postgresql://ep-prod.us-east-2.aws.neon.tech/neondb?sslmode=verify-full",
                "/etc/ssl/certs/ca-certificates.crt", snapshot);
    }

    @Test void acceptsRestrictedSqlCreatedRuntimeRoleOverVerifiedNeonTls() {
        assertThat(validate(snapshot(List.of(), minimumTableAccess()))).isEmpty();
    }

    @Test void rejectsDirectOrInheritedRoleMembership() {
        assertThat(validate(snapshot(List.of("neon_superuser"), minimumTableAccess())))
                .contains("RUNTIME_DATABASE_ROLE_MEMBERSHIP_PRESENT:neon_superuser");
        assertThat(validate(snapshot(List.of("runtime_group"), minimumTableAccess())))
                .contains("RUNTIME_DATABASE_ROLE_MEMBERSHIP_PRESENT:runtime_group");
    }

    @Test void rejectsTheOldElevatedLoginIdentity() {
        assertThat(validate(snapshot("swing_paper_runtime", List.of(), minimumTableAccess(),
                Set.of(), List.of()))).contains("RUNTIME_DATABASE_ROLE_INVALID");
    }

    @Test void rejectsLoginDisabledOrInheritEnabledRole() {
        var disabledLogin = new RuntimeDatabaseAccessAudit.AccessSnapshot(
                "swing_paper_runtime_limited", "neondb", false, false,
                false, false, false, false, false, false, false,
                List.of(), minimumTableAccess(), Set.of(), List.of());
        var inherited = new RuntimeDatabaseAccessAudit.AccessSnapshot(
                "swing_paper_runtime_limited", "neondb", true, true,
                false, false, false, false, false, false, false,
                List.of(), minimumTableAccess(), Set.of(), List.of());
        assertThat(validate(disabledLogin)).contains("RUNTIME_DATABASE_LOGIN_DISABLED");
        assertThat(validate(inherited)).contains("RUNTIME_DATABASE_INHERIT_ENABLED");
    }

    @Test void rejectsWrongRoleBroadPrivilegesProtectedReadsAndDestructiveAccess() {
        var tables = new ArrayList<>(minimumTableAccess());
        tables.add(new RuntimeDatabaseAccessAudit.TableAccess("historical_daily_price", true, false, false,
                false, false, false, false));
        tables.add(new RuntimeDatabaseAccessAudit.TableAccess("paper_signal", true, true, true,
                true, false, false, false));
        var badRole = new RuntimeDatabaseAccessAudit.AccessSnapshot("postgres", "neondb",
                true, false, true, false, false, false, false, true, true,
                List.of(), tables, Set.of(), List.of());
        var findings = RuntimeDatabaseAccessAudit.validate(
                "jdbc:postgresql://db.example.com/neondb?sslmode=require", "wrong-ca.pem", badRole);
        assertThat(findings).contains("RUNTIME_DATABASE_TARGET_OR_TLS_INVALID", "RUNTIME_DATABASE_CA_BUNDLE_INVALID",
                "RUNTIME_DATABASE_ROLE_INVALID", "RUNTIME_DATABASE_ELEVATED_ROLE",
                "RUNTIME_DATABASE_DDL_PRIVILEGE_PRESENT",
                "RUNTIME_DATABASE_PROTECTED_DATA_ACCESS:historical_daily_price",
                "RUNTIME_DATABASE_EXCESS_PRIVILEGE_PRESENT:paper_signal:DELETE");
    }

    @Test void rejectsMissingOperationalTablePrivileges() {
        var tables = REQUIRED.keySet().stream().map(name ->
                new RuntimeDatabaseAccessAudit.TableAccess(name, false, false, false,
                        false, false, false, false)).toList();
        var findings = validate(snapshot(List.of(), tables));
        assertThat(findings).anyMatch(x -> x.startsWith("RUNTIME_DATABASE_REQUIRED_PRIVILEGE_MISSING"));
    }

    @Test void acceptsUsageOnlyOnOperationalSequences() {
        var sequence = new RuntimeDatabaseAccessAudit.SequenceAccess(
                "public.daily_price_id_seq", false, true, false);
        var snapshot = snapshot("swing_paper_runtime_limited", List.of(), minimumTableAccess(),
                Set.of("public.daily_price_id_seq"), List.of(sequence));
        assertThat(validate(snapshot)).isEmpty();
    }

    @Test void rejectsSequenceReadsUpdatesAndUnexpectedSequenceAccess() {
        var expected = new RuntimeDatabaseAccessAudit.SequenceAccess(
                "public.daily_price_id_seq", true, true, true);
        var unexpected = new RuntimeDatabaseAccessAudit.SequenceAccess(
                "public.historical_daily_price_id_seq", false, true, false);
        var snapshot = snapshot("swing_paper_runtime_limited", List.of(), minimumTableAccess(),
                Set.of("public.daily_price_id_seq"), List.of(expected, unexpected));
        assertThat(validate(snapshot))
                .contains("RUNTIME_DATABASE_SEQUENCE_PRIVILEGE_EXCESS:public.daily_price_id_seq:SELECT",
                        "RUNTIME_DATABASE_SEQUENCE_PRIVILEGE_EXCESS:public.daily_price_id_seq:UPDATE",
                        "RUNTIME_DATABASE_UNEXPECTED_SEQUENCE_ACCESS:public.historical_daily_price_id_seq");
    }
}
