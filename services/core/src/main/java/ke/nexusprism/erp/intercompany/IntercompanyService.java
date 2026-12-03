package ke.nexusprism.erp.intercompany;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import ke.nexusprism.erp.accounting.AccountRepository;
import ke.nexusprism.erp.accounting.LedgerService;
import ke.nexusprism.erp.accounting.LedgerService.DraftLine;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.documents.DocumentMath;
import ke.nexusprism.erp.documents.DocumentMath.LineInput;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.entities.LegalEntityRepository.LegalEntity;
import ke.nexusprism.erp.purchasing.SupplierBillService;
import ke.nexusprism.erp.purchasing.SupplierBillService.BillInput;
import ke.nexusprism.erp.sales.SalesInvoiceService;
import ke.nexusprism.erp.sales.SalesInvoiceService.InvoicePosted;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Keeps the books of group companies in step when they trade with each other.
 *
 * <p>When a company posts an invoice to a customer that is another group company, the buyer
 * gets a matching draft bill from the seller. When the seller credits a group invoice, the
 * buyer's posted bill is credited in the same transaction.
 */
@Service
public class IntercompanyService {

    private static final String KRA_PIN = "^[A-Z][0-9]{9}[A-Z]$";

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;
    private final LedgerService ledger;
    private final SalesInvoiceService invoices;
    private final SupplierBillService bills;
    private final AuditService audit;

    public IntercompanyService(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts,
            LedgerService ledger, SalesInvoiceService invoices, SupplierBillService bills, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
        this.ledger = ledger;
        this.invoices = invoices;
        this.bills = bills;
        this.audit = audit;
    }

    /** Runs inside the posting transaction, so a refused credit also refuses the credit note. */
    @EventListener
    public void onInvoicePosted(InvoicePosted event) {
        var inv = invoices.header(event.invoiceId(), false);
        UUID buyer = buyerOf(inv.customerId());
        if (buyer == null) {
            return;
        }
        if (inv.kind().equals("CREDIT_NOTE")) {
            creditBuyer(inv, buyer);
        } else {
            // A matching bill is a convenience: if one cannot be made, the invoice still posts
            // and the reconciliation lists it.
            String problem = mirrorProblem(inv, buyer);
            if (problem == null) {
                createMatchingBill(inv, buyer);
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Matching bills
    // ------------------------------------------------------------------------------------

    /** Creates the buyer's matching draft bill for a posted group invoice, on request. */
    public UUID createMatchingBill(UUID invoiceId) {
        var inv = invoices.header(invoiceId, true);
        if (!inv.status().equals("POSTED") || !inv.kind().equals("INVOICE")) {
            throw unprocessable("Only posted invoices can be billed to a group company");
        }
        UUID buyer = buyerOf(inv.customerId());
        if (buyer == null) {
            throw unprocessable(inv.customerName() + " is not a group company");
        }
        String problem = mirrorProblem(inv, buyer);
        if (problem != null) {
            throw unprocessable(problem);
        }
        return createMatchingBill(inv, buyer);
    }

    private String mirrorProblem(SalesInvoiceService.Header inv, UUID buyerId) {
        LegalEntity seller = entities.require(inv.legalEntityId());
        LegalEntity buyer = entities.require(buyerId);
        if (existingBill(inv.id()).isPresent()) {
            return "The buyer already has a bill for " + inv.number();
        }
        if (!inv.currency().equals(buyer.baseCurrency()) && !seller.baseCurrency().equals(buyer.baseCurrency())) {
            return "Enter the bill in " + buyer.name() + " by hand: the companies keep books in different currencies";
        }
        var supplier = jdbc.sql("SELECT is_active FROM suppliers WHERE internal_entity_id = :entity")
                .param("entity", seller.id())
                .query(Boolean.class)
                .optional();
        if (supplier.isPresent() && !supplier.get()) {
            return "The supplier record for " + seller.name() + " is inactive";
        }
        return null;
    }

    private UUID createMatchingBill(SalesInvoiceService.Header inv, UUID buyerId) {
        LegalEntity seller = entities.require(inv.legalEntityId());
        LegalEntity buyer = entities.require(buyerId);
        UUID supplierId = ensureSupplier(seller);
        BigDecimal rate = inv.currency().equals(buyer.baseCurrency()) ? null : inv.exchangeRate();
        List<LineInput> lines = invoices.lines(inv.id()).stream()
                .map(l -> new LineInput(l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.businessLineId(), null))
                .toList();
        UUID billId = bills.createDraft(new BillInput(buyerId, supplierId, inv.number(), inv.invoiceDate(),
                inv.dueDate(), inv.currency(), rate, null,
                "Created from " + seller.name() + " invoice " + inv.number()
                        + ". Check the expense accounts, then post.", inv.businessLineId(), lines),
                seller.id(), inv.id());
        audit.record(AuthenticatedUser.userIdOrNull(), "INTERCOMPANY_BILL_CREATED", "supplier_bill", billId,
                Map.of("invoice", inv.number(), "seller", seller.code(), "buyer", buyer.code()));
        return billId;
    }

    private Optional<UUID> existingBill(UUID invoiceId) {
        return jdbc.sql("SELECT id FROM supplier_bills WHERE source_invoice_id = :id AND status <> 'CANCELLED'")
                .param("id", invoiceId)
                .query(UUID.class)
                .optional();
    }

    // ------------------------------------------------------------------------------------
    // Credit notes
    // ------------------------------------------------------------------------------------

    private void creditBuyer(SalesInvoiceService.Header creditNote, UUID buyerId) {
        record BillRow(UUID id, String number, String status, BigDecimal total, BigDecimal amountPaid,
                BigDecimal amountCredited, BigDecimal exchangeRate, UUID payableAccountId) {
        }
        var bill = jdbc.sql("""
                SELECT id, number, status, total, amount_paid, amount_credited, exchange_rate, payable_account_id
                FROM supplier_bills
                WHERE source_invoice_id = :invoice AND status <> 'CANCELLED'
                FOR UPDATE
                """)
                .param("invoice", creditNote.originalInvoiceId())
                .query(BillRow.class)
                .optional();
        if (bill.isEmpty()) {
            return; // the buyer never had a matching bill; the reconciliation shows the difference
        }
        BillRow b = bill.get();
        LegalEntity buyer = entities.require(buyerId);
        if (b.status().equals("DRAFT")) {
            throw unprocessable(buyer.name() + " has not posted its bill for this invoice yet. Post or cancel draft "
                    + b.number() + " in " + buyer.name() + " first.");
        }
        BigDecimal outstanding = b.total().subtract(b.amountPaid()).subtract(b.amountCredited());
        if (creditNote.total().compareTo(outstanding) > 0) {
            throw unprocessable(buyer.name() + " has already paid bill " + b.number() + " down to "
                    + outstanding.toPlainString() + ". Credit no more than that, or refund the difference.");
        }

        // Reverse the bill in proportion: payable down, VAT input and the bill's own accounts back.
        BigDecimal payableBase = DocumentMath.settlementInBase(b.amountPaid().add(b.amountCredited()),
                creditNote.total(), b.exchangeRate());
        BigDecimal vatBase = DocumentMath.toBase(creditNote.taxTotal(), b.exchangeRate());
        BigDecimal netBase = payableBase.subtract(vatBase);
        UUID defaultExpense = accounts.requireSystem(buyerId, "IC_EXPENSE").id();
        String memo = "Credit note " + creditNote.number() + " · " + entities.require(creditNote.legalEntityId()).name()
                + " (bill " + b.number() + ")";

        List<DraftLine> lines = new ArrayList<>();
        lines.add(DraftLine.debit(b.payableAccountId(), null, memo, payableBase));
        lines.add(DraftLine.credit(accounts.requireSystem(buyerId, "VAT_INPUT").id(), null, "VAT input", vatBase));
        var billLines = bills.lines(b.id());
        BigDecimal billNet = billLines.stream().map(SupplierBillService.LineView::netAmount)
                .reduce(Money.ZERO, BigDecimal::add);
        BigDecimal remaining = netBase;
        for (int i = 0; i < billLines.size(); i++) {
            var l = billLines.get(i);
            BigDecimal share = i == billLines.size() - 1 || billNet.signum() == 0 ? remaining
                    : netBase.multiply(l.netAmount()).divide(billNet, 2, RoundingMode.HALF_UP);
            remaining = remaining.subtract(share);
            lines.add(DraftLine.credit(l.expenseAccountId() != null ? l.expenseAccountId() : defaultExpense,
                    l.businessLineId(), l.description(), share));
            if (billNet.signum() == 0) {
                break;
            }
        }
        if (netBase.signum() < 0 || remaining.signum() != 0) {
            throw unprocessable("The credit does not convert cleanly to " + buyer.name() + "'s currency");
        }

        UUID creditId = UUID.randomUUID();
        var entry = ledger.post(new LedgerService.JournalDraft(buyerId, creditNote.invoiceDate(), memo,
                "INTERCOMPANY_CREDIT", creditId, null, lines));
        jdbc.sql("UPDATE supplier_bills SET amount_credited = amount_credited + :amount WHERE id = :id")
                .param("amount", creditNote.total())
                .param("id", b.id())
                .update();
        jdbc.sql("""
                INSERT INTO intercompany_credits (id, tenant_id, legal_entity_id, bill_id, source_entity_id,
                    credit_note_id, amount, journal_entry_id)
                VALUES (:id, :tenant, :entity, :bill, :source, :creditNote, :amount, :entry)
                """)
                .param("id", creditId)
                .param("tenant", TenantContext.require())
                .param("entity", buyerId)
                .param("bill", b.id())
                .param("source", creditNote.legalEntityId())
                .param("creditNote", creditNote.id())
                .param("amount", creditNote.total())
                .param("entry", entry.id())
                .update();
        audit.record(AuthenticatedUser.userIdOrNull(), "INTERCOMPANY_CREDIT", "supplier_bill", b.id(),
                Map.of("creditNote", creditNote.number(), "amount", creditNote.total().toPlainString()));
    }

    // ------------------------------------------------------------------------------------
    // Customer and supplier records for group companies
    // ------------------------------------------------------------------------------------

    public record SetupResult(int customersCreated, int suppliersCreated) {
    }

    /** Makes sure every active group company exists as a customer and as a supplier. */
    public SetupResult setup() {
        int customers = 0;
        int suppliers = 0;
        for (LegalEntity e : entities.findAll()) {
            if (!e.isActive()) {
                continue;
            }
            if (ensureParty("customers", e)) {
                customers++;
            }
            if (ensureParty("suppliers", e)) {
                suppliers++;
            }
        }
        if (customers + suppliers > 0) {
            audit.record(AuthenticatedUser.userIdOrNull(), "INTERCOMPANY_SETUP", "tenant", TenantContext.require(),
                    Map.of("customers", customers, "suppliers", suppliers));
        }
        return new SetupResult(customers, suppliers);
    }

    private UUID ensureSupplier(LegalEntity seller) {
        ensureParty("suppliers", seller);
        return jdbc.sql("SELECT id FROM suppliers WHERE internal_entity_id = :entity")
                .param("entity", seller.id())
                .query(UUID.class)
                .single();
    }

    /** Returns true when a record was created. {@code table} is a fixed name, never user input. */
    private boolean ensureParty(String table, LegalEntity e) {
        boolean exists = jdbc.sql("SELECT count(*) > 0 FROM " + table + " WHERE internal_entity_id = :entity")
                .param("entity", e.id())
                .query(Boolean.class)
                .single();
        if (exists) {
            return false;
        }
        String base = ("IC-" + e.code()).substring(0, Math.min(20, 3 + e.code().length()));
        String code = base;
        for (int n = 2; codeTaken(table, code); n++) {
            String suffix = "-" + n;
            code = base.substring(0, Math.min(base.length(), 20 - suffix.length())) + suffix;
        }
        jdbc.sql("INSERT INTO " + table + " (tenant_id, code, name, kra_pin, currency, payment_terms_days, "
                        + "internal_entity_id) VALUES (:tenant, :code, :name, :pin, :currency, 30, :entity)")
                .param("tenant", TenantContext.require())
                .param("code", code)
                .param("name", e.name())
                .param("pin", e.taxPin() != null && e.taxPin().matches(KRA_PIN) ? e.taxPin() : null)
                .param("currency", e.baseCurrency())
                .param("entity", e.id())
                .update();
        return true;
    }

    private boolean codeTaken(String table, String code) {
        return jdbc.sql("SELECT count(*) > 0 FROM " + table + " WHERE code = :code")
                .param("code", code)
                .query(Boolean.class)
                .single();
    }

    private UUID buyerOf(UUID customerId) {
        return jdbc.sql("SELECT internal_entity_id FROM customers WHERE id = :id")
                .param("id", customerId)
                .query((rs, n) -> rs.getObject(1, UUID.class))
                .list()
                .getFirst(); // null for an outside customer
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
