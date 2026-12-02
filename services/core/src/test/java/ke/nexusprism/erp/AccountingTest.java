package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

class AccountingTest extends ApiTestSupport {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    private static Map<String, Object> line(UUID account, String debit, String credit) {
        return Map.of("accountId", account, "debit", debit, "credit", credit);
    }

    @Test
    void newCompaniesGetTheDefaultChartAndBusinessLines() throws Exception {
        Tenant tenant = provisionTenant("chart");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");

        JsonNode accounts = getJson(token, "/api/v1/accounting/accounts?entityId=" + main);
        assertThat(accounts.size()).isGreaterThan(40);
        assertThat(accounts.findValuesAsString("systemKey")).contains("AR", "AP", "VAT_OUTPUT", "VAT_INPUT",
                "IC_RECEIVABLE", "IC_PAYABLE", "SALES", "BANK");

        JsonNode lines = getJson(token, "/api/v1/accounting/business-lines");
        assertThat(lines.findValuesAsString("code")).contains("CABLING", "DATACENTRE", "WEIGHING", "SOFTWARE", "SUPPORT");

        // A second company gets its own chart, separate from the first.
        JsonNode second = postJson(token, "/api/v1/legal-entities", Map.of(
                "code", "MILL", "name", "Millenium", "baseCurrency", "KES", "countryCode", "KE"));
        UUID mill = UUID.fromString(second.get("id").asString());
        assertThat(accountId(token, mill, "1100")).isNotEqualTo(accountId(token, main, "1100"));

        // Viewers can read the books but not post.
        String viewer = viewerToken(tenant);
        getJson(viewer, "/api/v1/accounting/accounts?entityId=" + main);
        UUID bank = accountId(token, main, "1010");
        send(viewer, "POST", "/api/v1/accounting/journals", Map.of(
                "entityId", main, "date", LocalDate.now().toString(), "memo", "Not allowed",
                "lines", List.of(line(bank, "1", "0"), line(bank, "0", "1"))), 403);
    }

    @Test
    void manualJournalsPostReverseAndFeedTheReports() throws Exception {
        Tenant tenant = provisionTenant("journal");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID bank = accountId(token, main, "1010");
        UUID capital = accountId(token, main, "3000");
        UUID rent = accountId(token, main, "6100");
        String today = LocalDate.now().toString();

        JsonNode capitalEntry = postJson(token, "/api/v1/accounting/journals", Map.of(
                "entityId", main, "date", today, "memo", "Share capital paid in",
                "lines", List.of(line(bank, "500000", "0"), line(capital, "0", "500000"))));
        assertThat(capitalEntry.at("/entry/number").asString()).isEqualTo("JE-000001");
        assertThat(capitalEntry.at("/entry/total").decimalValue()).isEqualByComparingTo("500000");

        JsonNode rentEntry = postJson(token, "/api/v1/accounting/journals", Map.of(
                "entityId", main, "date", today, "memo", "Office rent",
                "lines", List.of(line(rent, "45000", "0"), line(bank, "0", "45000"))));
        assertThat(rentEntry.at("/entry/number").asString()).isEqualTo("JE-000002");

        JsonNode tb = getJson(token, "/api/v1/accounting/reports/trial-balance?entityId=" + main);
        assertThat(tb.get("totalDebit").decimalValue()).isEqualByComparingTo("500000");
        assertThat(tb.get("totalCredit").decimalValue()).isEqualByComparingTo("500000");

        JsonNode pnl = getJson(token, "/api/v1/accounting/reports/profit-and-loss?entityId=" + main
                + "&from=" + today + "&to=" + today);
        assertThat(pnl.get("netProfit").decimalValue()).isEqualByComparingTo("-45000");

        // Reverse the rent: it disappears from the trial balance, and cannot be reversed twice.
        String rentId = rentEntry.at("/entry/id").asString();
        JsonNode reversal = send(token, "POST", "/api/v1/accounting/journals/" + rentId + "/reverse", Map.of(), 201);
        assertThat(reversal.at("/entry/reversalOf").asString()).isEqualTo(rentId);
        send(token, "POST", "/api/v1/accounting/journals/" + rentId + "/reverse", Map.of(), 409);

        JsonNode ledger = getJson(token, "/api/v1/accounting/reports/account-ledger?accountId=" + bank
                + "&from=" + today + "&to=" + today);
        assertThat(ledger.get("closingBalance").decimalValue()).isEqualByComparingTo("500000");
        assertThat(ledger.get("rows").size()).isEqualTo(3);
    }

    @Test
    void invalidEntriesAreRefused() throws Exception {
        Tenant tenant = provisionTenant("badje");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID bank = accountId(token, main, "1010");
        UUID capital = accountId(token, main, "3000");
        String today = LocalDate.now().toString();

        JsonNode unbalanced = send(token, "POST", "/api/v1/accounting/journals", Map.of(
                "entityId", main, "date", today, "memo", "Oops",
                "lines", List.of(line(bank, "100", "0"), line(capital, "0", "90"))), 422);
        assertThat(unbalanced.get("detail").asString()).contains("must be equal");

        // An account from another company's chart cannot be used.
        JsonNode other = postJson(token, "/api/v1/legal-entities", Map.of(
                "code", "OTHER", "name", "Other", "baseCurrency", "KES", "countryCode", "KE"));
        UUID otherBank = accountId(token, UUID.fromString(other.get("id").asString()), "1010");
        send(token, "POST", "/api/v1/accounting/journals", Map.of(
                "entityId", main, "date", today, "memo", "Cross-company",
                "lines", List.of(line(otherBank, "100", "0"), line(capital, "0", "100"))), 422);

        // Lock the books up to today: today's entries are refused, tomorrow's are fine.
        send(token, "PUT", "/api/v1/accounting/lock-date", Map.of("entityId", main, "lockedUntil", today), 200);
        JsonNode locked = send(token, "POST", "/api/v1/accounting/journals", Map.of(
                "entityId", main, "date", today, "memo", "Late",
                "lines", List.of(line(bank, "100", "0"), line(capital, "0", "100"))), 422);
        assertThat(locked.get("detail").asString()).contains("locked");
        postJson(token, "/api/v1/accounting/journals", Map.of(
                "entityId", main, "date", LocalDate.now().plusDays(1).toString(), "memo", "Next day",
                "lines", List.of(line(bank, "100", "0"), line(capital, "0", "100"))));
    }

    @Test
    void theDatabaseRefusesUnbalancedOrEditedJournals() throws Exception {
        Tenant tenant = provisionTenant("dbje");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID bank = accountId(token, main, "1010");

        // Bypassing the service: an entry with a single line fails at commit.
        assertThatThrownBy(() -> TenantContext.callAs(tenant.id(), () -> tx.execute(status -> {
            UUID entry = jdbc.sql("""
                    INSERT INTO journal_entries (tenant_id, legal_entity_id, number, entry_date, memo, source_type)
                    VALUES (:t, :e, 'X-1', current_date, 'bad', 'MANUAL') RETURNING id
                    """).param("t", tenant.id()).param("e", main).query(UUID.class).single();
            jdbc.sql("""
                    INSERT INTO journal_lines (tenant_id, legal_entity_id, entry_id, line_no, account_id, debit)
                    VALUES (:t, :e, :entry, 1, :a, 100)
                    """).param("t", tenant.id()).param("e", main).param("entry", entry).param("a", bank).update();
            return null;
        }))).hasStackTraceContaining("unbalanced");

        // Posted lines cannot be edited or deleted by the app.
        assertThatThrownBy(() -> TenantContext.callAs(tenant.id(),
                () -> jdbc.sql("UPDATE journal_lines SET debit = 0").update()))
                .isInstanceOf(DataAccessException.class)
                .rootCause().hasMessageContaining("permission denied");
        assertThatThrownBy(() -> TenantContext.callAs(tenant.id(),
                () -> jdbc.sql("DELETE FROM journal_entries").update()))
                .isInstanceOf(DataAccessException.class)
                .rootCause().hasMessageContaining("permission denied");
    }
}
