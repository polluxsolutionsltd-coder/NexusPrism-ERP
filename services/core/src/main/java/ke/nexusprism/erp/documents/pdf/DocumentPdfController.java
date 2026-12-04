package ke.nexusprism.erp.documents.pdf;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import ke.nexusprism.erp.commissions.CommissionService;
import ke.nexusprism.erp.countries.CountryPack;
import ke.nexusprism.erp.countries.CountryPacks;
import ke.nexusprism.erp.documents.TaxCode;
import ke.nexusprism.erp.payroll.GeneralPayCalculator;
import ke.nexusprism.erp.documents.pdf.PrintableDocument.Company;
import ke.nexusprism.erp.documents.pdf.PrintableDocument.Etims;
import ke.nexusprism.erp.documents.pdf.PrintableDocument.Field;
import ke.nexusprism.erp.documents.pdf.PrintableDocument.Line;
import ke.nexusprism.erp.documents.pdf.PrintableDocument.Party;
import ke.nexusprism.erp.documents.pdf.PrintableDocument.Table;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.etims.EtimsService;
import ke.nexusprism.erp.purchasing.PurchaseOrderController;
import ke.nexusprism.erp.purchasing.SupplierBillService;
import ke.nexusprism.erp.purchasing.SupplierPaymentService;
import ke.nexusprism.erp.sales.QuotationController;
import ke.nexusprism.erp.sales.ReceiptService;
import ke.nexusprism.erp.sales.SalesInvoiceService;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * PDF copies of the documents a company issues or records, each carrying the company's
 * logo and profile. {@code ?download=true} asks the browser to save the file instead of
 * showing it.
 */
@RestController
@RequestMapping("/api/v1/documents")
public class DocumentPdfController {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK);
    private static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final QuotationController quotations;
    private final SalesInvoiceService invoices;
    private final ReceiptService receipts;
    private final PurchaseOrderController orders;
    private final SupplierBillService bills;
    private final SupplierPaymentService payments;
    private final EtimsService etims;
    private final DocumentPdfRenderer renderer;
    private final CommissionService commissions;
    private final ke.nexusprism.erp.projects.CertificateController certificates;
    private final ke.nexusprism.erp.projects.HandoverController handovers;
    private final ke.nexusprism.erp.payroll.PayrollRunController payroll;

    public DocumentPdfController(JdbcClient jdbc, LegalEntityRepository entities, QuotationController quotations,
            SalesInvoiceService invoices, ReceiptService receipts, PurchaseOrderController orders,
            SupplierBillService bills, SupplierPaymentService payments, EtimsService etims,
            DocumentPdfRenderer renderer, CommissionService commissions,
            ke.nexusprism.erp.projects.CertificateController certificates,
            ke.nexusprism.erp.projects.HandoverController handovers,
            ke.nexusprism.erp.payroll.PayrollRunController payroll) {
        this.commissions = commissions;
        this.certificates = certificates;
        this.handovers = handovers;
        this.payroll = payroll;
        this.jdbc = jdbc;
        this.entities = entities;
        this.quotations = quotations;
        this.invoices = invoices;
        this.receipts = receipts;
        this.orders = orders;
        this.bills = bills;
        this.payments = payments;
        this.etims = etims;
        this.renderer = renderer;
    }

    // ---------------------------------------------------------------------------------
    // Sales
    // ---------------------------------------------------------------------------------

    @GetMapping("/quotations/{id}.pdf")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> quotation(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
        var q = quotations.get(id);
        var h = q.header();
        var entity = entities.require(h.legalEntityId());
        var fields = new ArrayList<Field>();
        fields.add(new Field("Date", date(h.quoteDate())));
        fields.add(new Field("Valid until", date(h.validUntil())));
        fields.add(new Field("Business line", h.businessLineName()));
        fields.add(new Field("Reference", h.reference()));
        fields.add(new Field("Currency", currencyNote(h.currency(), entity.baseCurrency(), h.exchangeRate())));
        var lines = q.lines().stream()
                .map(l -> line(CountryPacks.of(entity.countryCode()), l.lineNo(), l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.netAmount()))
                .toList();
        String watermark = h.status().equals("DECLINED") ? "DECLINED" : null;
        var doc = new PrintableDocument(company(entity), "QUOTATION", h.number(), watermark, "Prepared for",
                customer(h.customerId()), fields, lines, null, h.currency(),
                standardTotals(CountryPacks.of(entity.countryCode()), h.currency(), h.subtotal(), h.taxTotal(), h.total()), h.notes(),
                entity.paymentDetails(), null, List.of());
        return respond(doc, entity, download);
    }

    @GetMapping("/invoices/{id}.pdf")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> invoice(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
        var inv = invoices.get(id);
        var h = inv.header();
        var entity = entities.require(h.legalEntityId());
        boolean credit = h.kind().equals("CREDIT_NOTE");
        boolean posted = h.status().equals("POSTED");
        String title = credit ? "CREDIT NOTE" : posted ? "TAX INVOICE" : "INVOICE";

        var fields = new ArrayList<Field>();
        fields.add(new Field("Date", date(h.invoiceDate())));
        if (!credit) {
            fields.add(new Field("Due date", date(h.dueDate())));
        }
        if (credit && h.originalInvoiceId() != null) {
            fields.add(new Field("Credits invoice", invoices.header(h.originalInvoiceId(), false).number()));
        }
        fields.add(new Field("Business line", h.businessLineName()));
        fields.add(new Field("Reference", h.reference()));
        fields.add(new Field("Currency", currencyNote(h.currency(), entity.baseCurrency(), h.exchangeRate())));

        var lines = inv.lines().stream()
                .map(l -> line(CountryPacks.of(entity.countryCode()), l.lineNo(), l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.netAmount()))
                .toList();
        var totals = new ArrayList<>(standardTotals(CountryPacks.of(entity.countryCode()), h.currency(), h.subtotal(), h.taxTotal(), h.total()));
        if (!credit && posted && (h.amountPaid().signum() > 0 || h.amountCredited().signum() > 0)) {
            if (h.amountPaid().signum() > 0) {
                totals.add(new Field("Paid", money(h.amountPaid().negate())));
            }
            if (h.amountCredited().signum() > 0) {
                totals.add(new Field("Credited", money(h.amountCredited().negate())));
            }
            totals.add(new Field("Balance due (" + h.currency() + ")", money(h.balanceDue())));
        }

        String watermark = switch (h.status()) {
            case "DRAFT" -> "DRAFT";
            case "CANCELLED" -> "CANCELLED";
            default -> null;
        };
        var doc = new PrintableDocument(company(entity), title, h.number(), watermark, credit ? "Credit to" : "Bill to",
                customer(h.customerId()), fields, lines, null, h.currency(), totals, h.notes(),
                credit ? null : entity.paymentDetails(), posted ? etims(id) : null, List.of());
        return respond(doc, entity, download);
    }

    @GetMapping("/receipts/{id}.pdf")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> receipt(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
        var receipt = receipts.get(id);
        var r = receipt.receipt();
        var entity = entities.require(r.legalEntityId());
        var fields = List.of(
                new Field("Date", date(r.receiptDate())),
                new Field("Business line", r.businessLineName()),
                new Field("Method", label(r.method())),
                new Field("Reference", r.reference()),
                new Field("Received into", r.bankAccountName()),
                new Field("Currency", currencyNote(r.currency(), entity.baseCurrency(), r.exchangeRate())));
        var rows = receipt.allocations().stream().map(a -> List.of(a.invoiceNumber(), money(a.amount()))).toList();
        var totals = new ArrayList<Field>();
        totals.add(new Field("Amount received", money(r.amount())));
        if (r.withheldVat().signum() > 0) {
            totals.add(new Field("VAT withheld", money(r.withheldVat())));
        }
        if (r.withheldTax().signum() > 0) {
            totals.add(new Field("Withholding tax", money(r.withheldTax())));
        }
        totals.add(new Field("Total settled (" + r.currency() + ")", money(r.amount().add(r.withheldVat()).add(r.withheldTax()))));
        var doc = new PrintableDocument(company(entity), "RECEIPT", r.number(), null, "Received from",
                customer(r.customerId()), fields, null,
                new Table("Applied to", List.of("Invoice", "Amount (" + r.currency() + ")"), rows), r.currency(),
                totals, null, null, null, List.of("Received by"));
        return respond(doc, entity, download);
    }

    // ---------------------------------------------------------------------------------
    // Purchasing
    // ---------------------------------------------------------------------------------

    @GetMapping("/purchase-orders/{id}.pdf")
    @PreAuthorize("hasAuthority('purchasing.read')")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> purchaseOrder(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
        var po = orders.get(id);
        var h = po.header();
        var entity = entities.require(h.legalEntityId());
        var fields = new ArrayList<Field>();
        fields.add(new Field("Order date", date(h.orderDate())));
        fields.add(new Field("Expected by", date(h.expectedDate())));
        fields.add(new Field("Business line", h.businessLineName()));
        fields.add(new Field("Reference", h.reference()));
        fields.add(new Field("Currency", currencyNote(h.currency(), entity.baseCurrency(), h.exchangeRate())));
        if (h.approvedByName() != null) {
            fields.add(new Field("Approved by", h.approvedByName()
                    + (h.approvedAt() != null ? ", " + date(h.approvedAt().atZoneSameInstant(NAIROBI).toLocalDate()) : "")));
        }
        var lines = po.lines().stream()
                .map(l -> line(CountryPacks.of(entity.countryCode()), l.lineNo(), l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.netAmount()))
                .toList();
        String watermark = switch (h.status()) {
            case "DRAFT" -> "DRAFT";
            case "CANCELLED" -> "CANCELLED";
            default -> null;
        };
        var doc = new PrintableDocument(company(entity), "PURCHASE ORDER", h.number(), watermark, "Supplier",
                supplier(h.supplierId()), fields, lines, null, h.currency(),
                standardTotals(CountryPacks.of(entity.countryCode()), h.currency(), h.subtotal(), h.taxTotal(), h.total()), h.notes(), null, null,
                List.of("Prepared by", "Authorised by"));
        return respond(doc, entity, download);
    }

    @GetMapping("/bills/{id}.pdf")
    @PreAuthorize("hasAuthority('purchasing.read')")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> bill(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
        var bill = bills.get(id);
        var h = bill.header();
        var entity = entities.require(h.legalEntityId());
        var fields = new ArrayList<Field>();
        fields.add(new Field("Supplier invoice", h.supplierInvoiceNumber()));
        fields.add(new Field("Bill date", date(h.billDate())));
        fields.add(new Field("Due date", date(h.dueDate())));
        fields.add(new Field("Purchase order", h.purchaseOrderNumber()));
        fields.add(new Field("Business line", h.businessLineName()));
        fields.add(new Field("Currency", currencyNote(h.currency(), entity.baseCurrency(), h.exchangeRate())));
        var lines = bill.lines().stream()
                .map(l -> line(CountryPacks.of(entity.countryCode()), l.lineNo(), l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.netAmount()))
                .toList();
        var totals = new ArrayList<>(standardTotals(CountryPacks.of(entity.countryCode()), h.currency(), h.subtotal(), h.taxTotal(), h.total()));
        if (h.status().equals("POSTED") && (h.amountPaid().signum() > 0 || h.amountCredited().signum() > 0)) {
            if (h.amountPaid().signum() > 0) {
                totals.add(new Field("Paid", money(h.amountPaid().negate())));
            }
            if (h.amountCredited().signum() > 0) {
                totals.add(new Field("Credited", money(h.amountCredited().negate())));
            }
            totals.add(new Field("Balance due (" + h.currency() + ")", money(h.balanceDue())));
        }
        String watermark = switch (h.status()) {
            case "DRAFT" -> "DRAFT";
            case "CANCELLED" -> "CANCELLED";
            default -> null;
        };
        var doc = new PrintableDocument(company(entity), "SUPPLIER BILL", h.number(), watermark, "Supplier",
                supplier(h.supplierId()), fields, lines, null, h.currency(), totals, h.notes(), null, null,
                List.of("Checked by", "Approved for payment"));
        return respond(doc, entity, download);
    }

    @GetMapping("/payments/{id}.pdf")
    @PreAuthorize("hasAuthority('purchasing.read')")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> payment(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
        var payment = payments.get(id);
        var p = payment.payment();
        var entity = entities.require(p.legalEntityId());
        var fields = List.of(
                new Field("Date", date(p.paymentDate())),
                new Field("Business line", p.businessLineName()),
                new Field("Method", label(p.method())),
                new Field("Reference", p.reference()),
                new Field("Paid from", p.bankAccountName()),
                new Field("Currency", currencyNote(p.currency(), entity.baseCurrency(), p.exchangeRate())));
        var rows = payment.allocations().stream().map(a -> List.of(a.billNumber(), money(a.amount()))).toList();
        var totals = new ArrayList<Field>();
        totals.add(new Field("Amount paid", money(p.amount())));
        if (p.withheldVat().signum() > 0) {
            totals.add(new Field("VAT withheld", money(p.withheldVat())));
        }
        if (p.withheldTax().signum() > 0) {
            totals.add(new Field("Withholding tax", money(p.withheldTax())));
        }
        totals.add(new Field("Total settled (" + p.currency() + ")", money(p.amount().add(p.withheldVat()).add(p.withheldTax()))));
        var doc = new PrintableDocument(company(entity), "PAYMENT VOUCHER", p.number(), null, "Paid to",
                supplier(p.supplierId()), fields, null,
                new Table("Bills settled", List.of("Bill", "Amount (" + p.currency() + ")"), rows), p.currency(),
                totals, null, null, null, List.of("Prepared by", "Approved by", "Received by"));
        return respond(doc, entity, download);
    }

    // ---------------------------------------------------------------------------------
    // Commissions
    // ---------------------------------------------------------------------------------

    /**
     * A private commission statement for one agent: what each introduced invoice earned, what
     * has been paid, what is still owed, and the projection for ongoing agreements. Only
     * people who can see commissions can print it.
     */
    @GetMapping("/commission-statements/{agentId}.pdf")
    @PreAuthorize("hasAuthority('commissions.read')")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> commissionStatement(@PathVariable UUID agentId, @RequestParam UUID entityId,
            @RequestParam(required = false) UUID customerId, @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to, @RequestParam(defaultValue = "false") boolean download) {
        var entity = entities.require(entityId);
        var st = commissions.statement(entityId, agentId, customerId, from, to);
        String cur = entity.baseCurrency();
        LocalDate today = LocalDate.now(NAIROBI);

        var fields = new ArrayList<Field>();
        fields.add(new Field("Statement date", date(today)));
        fields.add(new Field("Period", from == null && to == null ? "All invoices to date"
                : (from == null ? "Up to " + date(to) : to == null ? "From " + date(from) : date(from) + " to " + date(to))));
        if (customerId != null) {
            fields.add(new Field("Customer", party("customers", customerId).name()));
        }
        fields.add(new Field("Currency", cur));
        fields.add(new Field("Classification", "Private and confidential"));

        var rows = st.rows().stream().map(c -> List.of(
                c.invoiceNumber() + " · " + c.customerName()
                        + (c.businessLineName() != null ? "\n" + c.businessLineName() : ""),
                date(c.invoiceDate()),
                (c.basis().equals("PERCENT") ? quantity(c.rate()) + "%" : "Fixed")
                        + (c.payableOn().equals("PAYMENT") ? ", on payment" : ", on invoice"),
                money(c.amountAfterCredits()),
                money(c.earned()),
                money(c.paid()),
                money(c.earned().subtract(c.paid())))).toList();
        var table = new Table("Commission on introduced business",
                List.of("Invoice and customer", "Invoice date", "Terms", "Commission", "Earned", "Paid", "Balance"),
                rows.isEmpty() ? List.of(List.of("No commission in this period", "", "", "", "", "", "")) : rows);

        var more = new ArrayList<Table>();
        if (!st.projections().isEmpty()) {
            var projRows = st.projections().stream().map(p -> List.of(
                    p.customerName() + (p.businessLineName() != null ? " · " + p.businessLineName() : ""),
                    (p.basis().equals("PERCENT") ? quantity(p.rate()) + "% before VAT" : cur + " " + money(p.fixedAmount())
                            + " per invoice"),
                    "Since " + date(p.startDate()) + (p.endDate() != null ? " to " + date(p.endDate()) : ""),
                    money(p.lastTwelveMonths()) + " (" + p.monthsCounted() + " mo)",
                    money(p.monthlyAverage()),
                    money(p.nextTwelveMonths()))).toList();
            more.add(new Table("Ongoing agreements: projected commission",
                    List.of("Customer", "Rate", "Running", "Recent commission", "Per month", "Next 12 months"),
                    projRows));
        }

        var totals = new ArrayList<Field>();
        totals.add(new Field("Commission earned", money(st.earned())));
        totals.add(new Field("Paid to agent", money(st.paid().negate())));
        if (st.billedUnpaid().signum() > 0) {
            totals.add(new Field("Of the balance: billed, payment in progress", money(st.billedUnpaid())));
        }
        if (st.dueNotBilled().signum() > 0) {
            totals.add(new Field("Of the balance: due, not yet billed", money(st.dueNotBilled())));
        }
        if (st.awaitingCustomer().signum() > 0) {
            totals.add(new Field("Not yet earned: awaiting customer payment", money(st.awaitingCustomer())));
        }
        totals.add(new Field("Balance owed to agent (" + cur + ")", money(st.balance())));

        String notes = "Private and confidential. Prepared for " + st.agent().name() + " and the management of "
                + entity.name() + " only; not to be shared with customers. Commission is worked out on invoice amounts "
                + "before VAT, is reduced by credit notes, and where due on payment, is earned as the customer pays. "
                + "Amounts paid include withholding tax deducted and paid to KRA on the agent's behalf."
                + (st.projections().isEmpty() ? ""
                        : " Projections average the commission of the last twelve months (or since the agreement began) "
                                + "and are estimates, not amounts owed.");
        String number = "STMT-" + st.agent().code() + "-" + today.toString().replace("-", "");
        var doc = new PrintableDocument(company(entity), "COMMISSION STATEMENT", number, "PRIVATE", "Agent",
                party("suppliers", st.agent().supplierId()), fields, null, table, cur, totals, notes, null, null,
                List.of("Prepared by", "Approved by"), more);
        return respond(doc, entity, download);
    }

    // ---------------------------------------------------------------------------------
    // Projects: test certificates and handovers
    // ---------------------------------------------------------------------------------

    private record ProjectInfo(UUID id, UUID entityId, String number, String name, UUID customerId) {
    }

    private ProjectInfo projectOf(String table, UUID id) {
        // The table name is one of two constants below, never user input.
        return jdbc.sql("SELECT p.id, p.legal_entity_id AS entity_id, p.number, p.name, p.customer_id FROM " + table
                + " d JOIN projects p ON p.id = d.project_id WHERE d.id = :id")
                .param("id", id)
                .query(ProjectInfo.class)
                .optional()
                .orElseThrow(() -> new ke.nexusprism.erp.web.ApiException(org.springframework.http.HttpStatus.NOT_FOUND,
                        "Document not found"));
    }

    @GetMapping("/certificates/{id}.pdf")
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> certificate(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
        var p = projectOf("test_certificates", id);
        var entity = entities.require(p.entityId());
        var c = certificates.get(p.id(), id);
        var h = c.header();
        boolean cable = h.kind().equals("CABLE_TEST");
        boolean calibration = h.kind().equals("CALIBRATION");
        var fields = new ArrayList<Field>();
        fields.add(new Field("Project", p.number() + " · " + p.name()));
        if (h.subject() != null) {
            fields.add(new Field(calibration ? "Equipment" : "Subject", h.subject()));
        }
        if (h.standard() != null) {
            fields.add(new Field("Standard", h.standard()));
        }
        fields.add(new Field("Tested on", date(h.testedOn())));
        fields.add(new Field("Tested by", h.testedBy()));
        if (h.instrument() != null) {
            fields.add(new Field("Instrument", h.instrument() + (h.instrumentSerial() != null ? ", S/N " + h.instrumentSerial() : "")));
        }
        if (h.instrumentCalibratedUntil() != null) {
            fields.add(new Field("Instrument calibrated until", date(h.instrumentCalibratedUntil())));
        }
        fields.add(new Field("Result", h.status().equals("ISSUED") ? h.result() : "Not issued"));
        List<String> columns;
        List<List<String>> rows;
        if (cable) {
            columns = List.of("#", "Link", "Length (m)", "Margin (dB)", "Result", "Remark");
            rows = c.results().stream().map(r -> List.of(String.valueOf(r.lineNo()), r.point(), num(r.lengthM()),
                    num(r.marginDb()), r.passed() ? "PASS" : "FAIL", nz(r.remark()))).toList();
        } else if (calibration) {
            columns = List.of("#", "Point", "Reference", "As found", "As left", "Tolerance", "Result");
            rows = c.results().stream().map(r -> List.of(String.valueOf(r.lineNo()), r.point(),
                    withUnit(r.reference(), r.unit()), withUnit(r.asFound(), r.unit()), withUnit(r.asLeft(), r.unit()),
                    r.tolerance() == null ? "" : "± " + withUnit(r.tolerance(), r.unit()),
                    r.passed() ? "PASS" : "FAIL")).toList();
        } else {
            columns = List.of("#", "Check", "Reading", "Result", "Remark");
            rows = c.results().stream().map(r -> List.of(String.valueOf(r.lineNo()), r.point(),
                    withUnit(r.asLeft() != null ? r.asLeft() : r.reference(), r.unit()), r.passed() ? "PASS" : "FAIL",
                    nz(r.remark()))).toList();
        }
        String summary = h.points() + " point" + (h.points() == 1 ? "" : "s") + " tested, "
                + (h.points() - h.failures()) + " passed, " + h.failures() + " failed.";
        String notes = summary + (h.notes() != null ? " " + h.notes() : "")
                + (h.status().equals("ISSUED") && h.issuedByName() != null
                        ? " Issued by " + h.issuedByName() + " on "
                                + date(h.issuedAt().atZoneSameInstant(NAIROBI).toLocalDate()) + "." : "");
        var doc = new PrintableDocument(company(entity), certificateTitle(h.kind()), h.number(),
                h.status().equals("ISSUED") ? null : "DRAFT", p.customerId() != null ? "Prepared for" : "Project",
                p.customerId() != null ? customer(p.customerId()) : new Party(p.name(), null, null, null, null),
                fields, null, new Table(h.title(), columns, rows), null, List.of(), notes, null, null,
                List.of("Tested by", "Checked by"), List.of());
        return respond(doc, entity, download);
    }

    @GetMapping("/handovers/{id}.pdf")
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> handover(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
        var p = projectOf("project_handovers", id);
        var entity = entities.require(p.entityId());
        var ho = handovers.get(p.id(), id);
        var h = ho.header();
        var fields = new ArrayList<Field>();
        fields.add(new Field("Project", p.number() + " · " + p.name()));
        fields.add(new Field("Handover date", date(h.handoverDate())));
        if (h.warrantyUntil() != null) {
            fields.add(new Field("Warranty and support until", date(h.warrantyUntil())));
        }
        if (h.recipientName() != null) {
            fields.add(new Field("Received by", h.recipientName() + (h.recipientTitle() != null ? ", " + h.recipientTitle() : "")));
        }
        var table = new Table("Certificates handed over", List.of("Certificate", "Kind", "Title", "Result"),
                ho.certificates().isEmpty() ? List.of(List.of("None attached", "", "", ""))
                        : ho.certificates().stream().map(c -> List.of(c.number(), certificateTitle(c.kind()).toLowerCase(Locale.ROOT),
                                c.title(), c.result())).toList());
        var more = new ArrayList<Table>();
        more.add(new Table("Scope delivered", List.of("Description"), List.of(List.of(h.scope()))));
        if (h.snags() != null) {
            more.add(new Table("Outstanding items accepted at handover", List.of("#", "Item"),
                    java.util.stream.IntStream.range(0, h.snags().lines().toList().size())
                            .mapToObj(i -> List.of(String.valueOf(i + 1), h.snags().lines().toList().get(i)))
                            .toList()));
        }
        PrintableDocument.Signed signed = null;
        List<String> boxes = List.of("Customer representative", "For " + entity.name());
        if (h.status().equals("SIGNED")) {
            signed = new PrintableDocument.Signed("Accepted for the customer", handovers.signature(id),
                    h.recipientName() + (h.recipientTitle() != null ? ", " + h.recipientTitle() : ""),
                    "Signed " + h.signedAt().atZoneSameInstant(NAIROBI)
                            .format(DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.UK))
                            + (h.witnessedByName() != null ? " · witnessed by " + h.witnessedByName() : ""));
            boxes = List.of();
        }
        String notes = "By signing, the customer accepts the works described as complete and handed over, subject to "
                + "the outstanding items listed. The warranty and support period runs from the handover date.";
        var doc = new PrintableDocument(company(entity), "HANDOVER CERTIFICATE", h.number(),
                h.status().equals("SIGNED") ? null : "DRAFT", "Customer",
                p.customerId() != null ? customer(p.customerId()) : new Party(p.name(), null, null, null, null),
                fields, null, table, null, List.of(), notes, null, null, boxes, more, signed);
        return respond(doc, entity, download);
    }

    /** A payslip. Payroll staff can print any; employees their own from approved runs. */
    @GetMapping("/payslips/{id}.pdf")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> payslip(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
        var d = payroll.payslip(id);
        var s = d.payslip();
        var r = d.run();
        var entity = entities.require(r.legalEntityId());
        String month = r.period().format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK));
        var fields = new ArrayList<Field>();
        fields.add(new Field("Pay period", month));
        fields.add(new Field("Pay date", date(r.payDate())));
        fields.add(new Field("Staff number", s.staffCode()));
        if (s.jobTitle() != null) {
            fields.add(new Field("Job title", s.jobTitle()));
        }
        if (s.department() != null) {
            fields.add(new Field("Department", s.department()));
        }
        fields.add(new Field("NSSF number", s.nssfNumber() == null ? "Not given" : s.nssfNumber()));
        fields.add(new Field("SHA number", s.shifNumber() == null ? "Not given" : s.shifNumber()));
        fields.add(new Field("Paid to", s.payTo()));
        var earnings = new ArrayList<List<String>>();
        var deductions = new ArrayList<List<String>>();
        for (var l : d.lines()) {
            if (l.kind().equals("EARNING")) {
                earnings.add(List.of(l.name() + (l.taxable() ? "" : " (not taxable)"), money(l.amount())));
            } else {
                deductions.add(List.of(l.name(), money(l.amount())));
            }
        }
        earnings.add(List.of("Gross pay", money(s.grossPay())));
        var more = new ArrayList<Table>();
        if (s.countryCode().equals("KE")) {
            var statutory = new ArrayList<List<String>>();
            statutory.add(List.of("NSSF tier I", money(s.nssfTier1())));
            statutory.add(List.of("NSSF tier II", money(s.nssfTier2())));
            statutory.add(List.of("SHIF", money(s.shif())));
            statutory.add(List.of("Affordable housing levy", money(s.housingLevy())));
            statutory.add(List.of("PAYE", money(s.paye())));
            more.add(new Table("Statutory deductions", List.of("Deduction", "Amount"), statutory));
            if (!deductions.isEmpty()) {
                more.add(new Table("Other deductions", List.of("Deduction", "Amount"), deductions));
            }
            more.add(new Table("Tax calculation", List.of("", "Amount"), List.of(
                    List.of("Taxable earnings", money(s.taxableGross())),
                    List.of("Less NSSF, SHIF and housing levy", money(s.taxableGross().subtract(s.taxablePay()))),
                    List.of("Taxable pay", money(s.taxablePay())),
                    List.of("Tax charged", money(s.taxCharged())),
                    List.of("Less personal relief", money(s.personalRelief())),
                    List.of("PAYE", money(s.paye())))));
            more.add(new Table("Paid by the employer on top of your pay", List.of("Contribution", "Amount"), List.of(
                    List.of("NSSF (employer)", money(s.employerNssf())),
                    List.of("Affordable housing levy (employer)", money(s.employerHousing())),
                    List.of("NITA levy", money(s.nita())))));
        } else {
            var amounts = PAYSLIP_JSON.readValue(s.statutory(), GeneralPayCalculator.Amount[].class);
            var statutory = new ArrayList<List<String>>();
            var employer = new ArrayList<List<String>>();
            for (var a : amounts) {
                if (a.employee().signum() != 0) {
                    statutory.add(List.of(a.label(), money(a.employee())));
                }
                if (a.employer().signum() != 0) {
                    employer.add(List.of(a.label(), money(a.employer())));
                }
            }
            statutory.add(List.of("Income tax (PAYE)", money(s.paye())));
            more.add(new Table("Statutory deductions", List.of("Deduction", "Amount"), statutory));
            if (!deductions.isEmpty()) {
                more.add(new Table("Other deductions", List.of("Deduction", "Amount"), deductions));
            }
            var tax = new ArrayList<List<String>>();
            tax.add(List.of("Taxable earnings", money(s.taxableGross())));
            if (s.taxableGross().compareTo(s.taxablePay()) != 0) {
                tax.add(List.of("Less contributions allowed before tax", money(s.taxableGross().subtract(s.taxablePay()))));
            }
            tax.add(List.of("Taxable pay", money(s.taxablePay())));
            if (s.personalRelief().signum() != 0) {
                tax.add(List.of("Tax charged", money(s.taxCharged())));
                tax.add(List.of("Less personal relief", money(s.personalRelief())));
            }
            tax.add(List.of("Income tax", money(s.paye())));
            more.add(new Table("Tax calculation", List.of("", "Amount"), tax));
            if (!employer.isEmpty()) {
                more.add(new Table("Paid by the employer on top of your pay", List.of("Contribution", "Amount"),
                        employer));
            }
        }
        BigDecimal deducted = s.grossPay().subtract(s.netPay());
        var doc = new PrintableDocument(company(entity), "PAYSLIP", r.number() + "/" + s.staffCode(),
                r.status().equals("DRAFT") ? "DRAFT" : null, "Employee",
                new Party(s.staffName(), s.kraPin(), null, null, null), fields, null,
                new Table("Earnings", List.of("Earning", "Amount"), earnings), entity.baseCurrency(),
                List.of(new Field("Gross pay", money(s.grossPay())), new Field("Total deductions", money(deducted)),
                        new Field("Net pay", money(s.netPay()))),
                "This payslip is confidential.", null, null, List.of(), more);
        return respond(doc, entity, download);
    }

    private static final tools.jackson.databind.ObjectMapper PAYSLIP_JSON = new tools.jackson.databind.ObjectMapper();

    private static String certificateTitle(String kind) {
        return switch (kind) {
            case "CABLE_TEST" -> "CABLE TEST CERTIFICATE";
            case "CALIBRATION" -> "CALIBRATION CERTIFICATE";
            case "COMMISSIONING" -> "COMMISSIONING CERTIFICATE";
            default -> "TEST CERTIFICATE";
        };
    }

    private static String num(BigDecimal v) {
        return v == null ? "" : v.stripTrailingZeros().toPlainString();
    }

    private static String withUnit(BigDecimal v, String unit) {
        return v == null ? "" : num(v) + (unit == null ? "" : " " + unit);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    // ---------------------------------------------------------------------------------

    private ResponseEntity<byte[]> respond(PrintableDocument doc, LegalEntityRepository.LegalEntity entity, boolean download) {
        byte[] pdf = renderer.render(doc);
        String filename = (entity.code() + "-" + doc.number()).replaceAll("[^A-Za-z0-9._-]", "_") + ".pdf";
        ContentDisposition disposition = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(filename).build();
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .cacheControl(CacheControl.noStore())
                .body(pdf);
    }

    private Company company(LegalEntityRepository.LegalEntity e) {
        byte[] logo = e.hasLogo() ? entities.findLogo(e.id()).map(LegalEntityRepository.Logo::image).orElse(null) : null;
        var pack = CountryPacks.of(e.countryCode());
        return new Company(e.name(), e.taxPin(), e.address(), e.phone(), e.email(), e.website(), logo,
                pack.taxIdLabel(), pack.taxName());
    }

    private Party customer(UUID id) {
        return party("customers", id);
    }

    private Party supplier(UUID id) {
        return party("suppliers", id);
    }

    private Party party(String table, UUID id) {
        // The table name is one of two constants above, never user input.
        return jdbc.sql("SELECT name, kra_pin, address, email, phone FROM " + table + " WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Party(rs.getString("name"), rs.getString("kra_pin"), rs.getString("address"),
                        rs.getString("email"), rs.getString("phone")))
                .single();
    }

    private Etims etims(UUID invoiceId) {
        var s = etims.forInvoice(invoiceId);
        if (s == null) {
            return null;
        }
        if (!s.status().equals("SUBMITTED")) {
            return new Etims("KRA eTIMS", List.of(new Field("Status", label(s.status()))), null,
                    "This document has not yet been signed by KRA eTIMS.");
        }
        var fields = new ArrayList<Field>();
        fields.add(new Field("CU serial number", s.sdcId()));
        fields.add(new Field("CU invoice number", s.sdcId() != null && s.receiptNumber() != null
                ? s.sdcId() + "/" + s.receiptNumber() : null));
        fields.add(new Field("Receipt number", s.receiptNumber() != null
                ? s.receiptNumber() + (s.totalReceiptNumber() != null ? " of " + s.totalReceiptNumber() : "") : null));
        fields.add(new Field("Internal data", s.internalData()));
        fields.add(new Field("Receipt signature", s.receiptSignature()));
        fields.add(new Field("MRC number", s.mrcNumber()));
        fields.add(new Field("Signed", s.signedAt() != null
                ? s.signedAt().atZoneSameInstant(NAIROBI).format(DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.UK))
                : null));
        String note = "SIMULATOR".equals(s.mode())
                ? "Signed by the eTIMS simulator for testing. This is not a valid KRA tax invoice."
                : null;
        return new Etims("KRA eTIMS control unit information", fields, s.verificationUrl(), note);
    }

    // ---------------------------------------------------------------------------------
    // Formatting
    // ---------------------------------------------------------------------------------

    private static Line line(CountryPack pack, int no, String itemCode, String description, BigDecimal qty, BigDecimal price,
            BigDecimal discount, String taxCode, BigDecimal net) {
        String disc = discount == null || discount.signum() == 0 ? null : quantity(discount) + "%";
        return new Line(String.valueOf(no), itemCode, description, quantity(qty), money(price), disc, pack.shortLabel(TaxCode.parse(taxCode)), money(net));
    }

    private static List<Field> standardTotals(CountryPack pack, String currency, BigDecimal subtotal, BigDecimal tax,
            BigDecimal total) {
        return List.of(new Field("Subtotal", money(subtotal)), new Field(pack.taxName(), money(tax)),
                new Field("Total (" + currency + ")", money(total)));
    }

    private static String currencyNote(String currency, String base, BigDecimal rate) {
        if (currency.equals(base) || rate == null) {
            return currency;
        }
        return currency + " (1 " + currency + " = " + quantity(rate) + " " + base + ")";
    }

    static String money(BigDecimal v) {
        if (v == null) {
            return "";
        }
        var f = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.UK));
        return f.format(v);
    }

    static String quantity(BigDecimal v) {
        if (v == null) {
            return "";
        }
        var f = new DecimalFormat("#,##0.####", DecimalFormatSymbols.getInstance(Locale.UK));
        return f.format(v);
    }

    private static String date(LocalDate d) {
        return d == null ? null : d.format(DATE);
    }

    private static String label(String code) {
        if (code == null) {
            return null;
        }
        String s = code.replace('_', ' ').toLowerCase(Locale.ROOT);
        return s.equals("mpesa") ? "M-PESA" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
