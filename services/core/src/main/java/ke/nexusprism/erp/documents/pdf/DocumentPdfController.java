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
import ke.nexusprism.erp.documents.TaxCode;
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

    public DocumentPdfController(JdbcClient jdbc, LegalEntityRepository entities, QuotationController quotations,
            SalesInvoiceService invoices, ReceiptService receipts, PurchaseOrderController orders,
            SupplierBillService bills, SupplierPaymentService payments, EtimsService etims,
            DocumentPdfRenderer renderer, CommissionService commissions) {
        this.commissions = commissions;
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
                .map(l -> line(l.lineNo(), l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.netAmount()))
                .toList();
        String watermark = h.status().equals("DECLINED") ? "DECLINED" : null;
        var doc = new PrintableDocument(company(entity), "QUOTATION", h.number(), watermark, "Prepared for",
                customer(h.customerId()), fields, lines, null, h.currency(),
                standardTotals(h.currency(), h.subtotal(), h.taxTotal(), h.total()), h.notes(),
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
                .map(l -> line(l.lineNo(), l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.netAmount()))
                .toList();
        var totals = new ArrayList<>(standardTotals(h.currency(), h.subtotal(), h.taxTotal(), h.total()));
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
                .map(l -> line(l.lineNo(), l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.netAmount()))
                .toList();
        String watermark = switch (h.status()) {
            case "DRAFT" -> "DRAFT";
            case "CANCELLED" -> "CANCELLED";
            default -> null;
        };
        var doc = new PrintableDocument(company(entity), "PURCHASE ORDER", h.number(), watermark, "Supplier",
                supplier(h.supplierId()), fields, lines, null, h.currency(),
                standardTotals(h.currency(), h.subtotal(), h.taxTotal(), h.total()), h.notes(), null, null,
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
                .map(l -> line(l.lineNo(), l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.netAmount()))
                .toList();
        var totals = new ArrayList<>(standardTotals(h.currency(), h.subtotal(), h.taxTotal(), h.total()));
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
        return new Company(e.name(), e.taxPin(), e.address(), e.phone(), e.email(), e.website(), logo);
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

    private static Line line(int no, String itemCode, String description, BigDecimal qty, BigDecimal price,
            BigDecimal discount, String taxCode, BigDecimal net) {
        String disc = discount == null || discount.signum() == 0 ? null : quantity(discount) + "%";
        return new Line(String.valueOf(no), itemCode, description, quantity(qty), money(price), disc, tax(taxCode), money(net));
    }

    private static List<Field> standardTotals(String currency, BigDecimal subtotal, BigDecimal tax, BigDecimal total) {
        return List.of(new Field("Subtotal", money(subtotal)), new Field("VAT", money(tax)),
                new Field("Total (" + currency + ")", money(total)));
    }

    private static String tax(String code) {
        return switch (TaxCode.parse(code)) {
            case A -> "Exempt";
            case B -> "16%";
            case C -> "0%";
            case D -> "Non-VAT";
            case E -> "8%";
        };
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
