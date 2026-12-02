package ke.nexusprism.erp.etims;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.documents.DocumentMath;
import ke.nexusprism.erp.documents.TaxCode;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.sales.SalesInvoiceService;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Queues posted invoices and credit notes for eTIMS and sends them.
 *
 * <ol>
 *   <li>When an invoice is posted, a PENDING submission is written in the same
 *       transaction, with its eTIMS invoice number and the full request.</li>
 *   <li>After the commit, the request is sent outside any database transaction, so a slow
 *       or unreachable KRA never holds locks or rolls back an invoice.</li>
 *   <li>The outcome is saved: SUBMITTED with KRA's signature, or FAILED with the error, to
 *       be retried from the portal.</li>
 * </ol>
 */
@Service
public class EtimsService {

    private static final Logger log = LoggerFactory.getLogger(EtimsService.class);
    private static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final LegalEntityRepository entities;
    private final SequenceService sequences;
    private final SalesInvoiceService invoices;
    private final SimulatorEtimsClient simulator;
    private final OscuEtimsClient oscu;
    private final ObjectMapper json;

    public EtimsService(JdbcClient jdbc, TransactionTemplate tx, LegalEntityRepository entities,
            SequenceService sequences, SalesInvoiceService invoices, SimulatorEtimsClient simulator,
            OscuEtimsClient oscu, ObjectMapper json) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.entities = entities;
        this.sequences = sequences;
        this.invoices = invoices;
        this.simulator = simulator;
        this.oscu = oscu;
        this.json = json;
    }

    // ------------------------------------------------------------------------------------
    // Settings
    // ------------------------------------------------------------------------------------

    public EtimsSettings settings(UUID entityId) {
        return jdbc.sql("""
                SELECT legal_entity_id, mode, branch_id, device_serial, base_url, cmc_key, default_item_class_code,
                       default_package_unit, default_quantity_unit
                FROM etims_settings WHERE legal_entity_id = :entity
                """)
                .param("entity", entityId)
                .query(EtimsSettings.class)
                .optional()
                .orElse(EtimsSettings.off(entityId));
    }

    /** Saves settings. A blank communication key keeps the stored one. */
    public void saveSettings(EtimsSettings s) {
        jdbc.sql("""
                INSERT INTO etims_settings (legal_entity_id, tenant_id, mode, branch_id, device_serial, base_url, cmc_key,
                    default_item_class_code, default_package_unit, default_quantity_unit, updated_at)
                VALUES (:entity, :tenant, :mode, :branch, :serial, :url, :key, :cls, :pkg, :qty, now())
                ON CONFLICT (legal_entity_id) DO UPDATE SET mode = EXCLUDED.mode, branch_id = EXCLUDED.branch_id,
                    device_serial = EXCLUDED.device_serial, base_url = EXCLUDED.base_url,
                    cmc_key = coalesce(EXCLUDED.cmc_key, etims_settings.cmc_key),
                    default_item_class_code = EXCLUDED.default_item_class_code,
                    default_package_unit = EXCLUDED.default_package_unit,
                    default_quantity_unit = EXCLUDED.default_quantity_unit, updated_at = now()
                """)
                .param("entity", s.legalEntityId())
                .param("tenant", TenantContext.require())
                .param("mode", s.mode())
                .param("branch", s.branchId())
                .param("serial", s.deviceSerial())
                .param("url", s.baseUrl())
                .param("key", s.cmcKey() == null || s.cmcKey().isBlank() ? null : s.cmcKey())
                .param("cls", s.defaultItemClassCode())
                .param("pkg", s.defaultPackageUnit())
                .param("qty", s.defaultQuantityUnit())
                .update();
    }

    // ------------------------------------------------------------------------------------
    // Queueing and sending
    // ------------------------------------------------------------------------------------

    /** Runs inside the posting transaction: queue the submission, or do nothing if eTIMS is off. */
    @EventListener
    public void onInvoicePosted(SalesInvoiceService.InvoicePosted event) {
        var settings = settings(event.entityId());
        if (!settings.enabled()) {
            return;
        }
        UUID id = UUID.randomUUID();
        long number = sequences.nextValue(event.entityId(), "ETIMS");
        Map<String, Object> request = null;
        String error = null;
        try {
            request = buildRequest(event.invoiceId(), number, settings);
        } catch (ApiException e) {
            // Never block posting: queue it as failed with the reason, to fix and resend.
            error = e.getMessage();
        }
        jdbc.sql("""
                INSERT INTO etims_submissions (id, tenant_id, legal_entity_id, invoice_id, mode, etims_number, request,
                                               status, last_error)
                VALUES (:id, :tenant, :entity, :invoice, :mode, :number, CAST(:request AS jsonb), :status, :error)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", event.entityId())
                .param("invoice", event.invoiceId())
                .param("mode", settings.mode())
                .param("number", number)
                .param("request", request == null ? null : json.writeValueAsString(request))
                .param("status", error == null ? "PENDING" : "FAILED")
                .param("error", error)
                .update();
    }

    /** After the invoice is committed, try to send it straight away. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void afterInvoiceCommitted(SalesInvoiceService.InvoicePosted event) {
        UUID submissionId = jdbc.sql("SELECT id FROM etims_submissions WHERE invoice_id = :invoice")
                .param("invoice", event.invoiceId())
                .query(UUID.class)
                .optional()
                .orElse(null);
        if (submissionId != null) {
            try {
                send(submissionId);
            } catch (RuntimeException e) {
                // The submission stays PENDING and can be retried; the invoice is already posted.
                log.warn("eTIMS submission {} could not be sent: {}", submissionId, e.getMessage());
            }
        }
    }

    /** Sends a pending or failed submission. Returns its state afterwards. */
    public Submission send(UUID submissionId) {
        record Work(UUID entityId, UUID invoiceId, String mode, String status, long number, String request) {
        }
        Work work = tx.execute(status -> jdbc.sql("""
                        SELECT legal_entity_id, invoice_id, mode, status, etims_number, request
                        FROM etims_submissions WHERE id = :id
                        """)
                .param("id", submissionId)
                .query((rs, n) -> new Work(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getLong(5), rs.getString(6)))
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "eTIMS submission not found")));
        if ("SUBMITTED".equals(work.status())) {
            return tx.execute(status -> get(submissionId));
        }
        var settings = tx.execute(status -> settings(work.entityId()));
        var entity = tx.execute(status -> entities.require(work.entityId()));

        // A request that could not be built when queued (for example a credit note whose
        // invoice was not yet signed) is built again now.
        Map<String, Object> request = null;
        String buildError = null;
        if (work.request() != null) {
            request = json.readValue(work.request(), new TypeReference<Map<String, Object>>() {});
        } else {
            try {
                request = tx.execute(status -> buildRequest(work.invoiceId(), work.number(), settings));
                String body = json.writeValueAsString(request);
                tx.executeWithoutResult(status -> jdbc.sql(
                                "UPDATE etims_submissions SET request = CAST(:r AS jsonb) WHERE id = :id")
                        .param("r", body).param("id", submissionId).update());
            } catch (ApiException e) {
                buildError = e.getMessage();
            }
        }
        final Map<String, Object> toSend = request;

        EtimsClient.Result result;
        if (buildError != null) {
            result = EtimsClient.Result.failed(buildError, null);
        } else if (entity.taxPin() == null || entity.taxPin().isBlank()) {
            result = EtimsClient.Result.failed("Company " + entity.code() + " has no KRA PIN", null);
        } else if (!work.mode().equals(settings.mode())) {
            result = EtimsClient.Result.failed("eTIMS mode changed to " + settings.mode() + " since this invoice was "
                    + "queued in " + work.mode() + " mode", null);
        } else {
            result = ("OSCU".equals(work.mode()) ? oscu : simulator).send(settings, entity.taxPin(), toSend);
        }

        tx.executeWithoutResult(status -> {
            if (result.ok()) {
                jdbc.sql("""
                        UPDATE etims_submissions SET status = 'SUBMITTED', attempts = attempts + 1, last_error = NULL,
                               response = CAST(:response AS jsonb), receipt_number = :rcptNo,
                               total_receipt_number = :totRcptNo, internal_data = :intrl, receipt_signature = :sign,
                               sdc_id = :sdc, mrc_number = :mrc, signed_at = now(), updated_at = now()
                        WHERE id = :id
                        """)
                        .param("id", submissionId)
                        .param("response", json.writeValueAsString(result.response()))
                        .param("rcptNo", result.receiptNumber())
                        .param("totRcptNo", result.totalReceiptNumber())
                        .param("intrl", result.internalData())
                        .param("sign", result.receiptSignature())
                        .param("sdc", result.sdcId())
                        .param("mrc", result.mrcNumber())
                        .update();
            } else {
                jdbc.sql("""
                        UPDATE etims_submissions SET status = 'FAILED', attempts = attempts + 1, last_error = :error,
                               response = CAST(:response AS jsonb), updated_at = now()
                        WHERE id = :id
                        """)
                        .param("id", submissionId)
                        .param("error", result.errorMessage())
                        .param("response", result.response() == null ? null : json.writeValueAsString(result.response()))
                        .update();
            }
        });
        return tx.execute(status -> get(submissionId));
    }

    // ------------------------------------------------------------------------------------
    // The OSCU sales request
    // ------------------------------------------------------------------------------------

    /**
     * Builds the OSCU {@code saveTrnsSalesOsdc} request. Amounts are in the company's base
     * currency (KES) at the invoice's exchange rate, totalled per eTIMS tax type.
     */
    Map<String, Object> buildRequest(UUID invoiceId, long etimsNumber, EtimsSettings settings) {
        var invoice = invoices.get(invoiceId);
        var h = invoice.header();
        var entity = entities.require(h.legalEntityId());
        boolean refund = h.kind().equals("CREDIT_NOTE");
        String customerPin = jdbc.sql("SELECT kra_pin FROM customers WHERE id = :id").param("id", h.customerId())
                .query(String.class).optional().orElse(null);

        Long originalNumber = null;
        if (refund) {
            originalNumber = jdbc.sql("""
                            SELECT etims_number FROM etims_submissions WHERE invoice_id = :id AND status = 'SUBMITTED'
                            """)
                    .param("id", h.originalInvoiceId())
                    .query(Long.class)
                    .optional()
                    .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                            "The credited invoice has not been signed by eTIMS yet; send it first, then resend this credit note"));
        }

        Map<TaxCode, BigDecimal> taxable = new EnumMap<>(TaxCode.class);
        Map<TaxCode, BigDecimal> tax = new EnumMap<>(TaxCode.class);
        for (TaxCode t : TaxCode.values()) {
            taxable.put(t, Money.ZERO);
            tax.put(t, Money.ZERO);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        BigDecimal rate = h.exchangeRate();
        for (var l : invoice.lines()) {
            TaxCode code = TaxCode.parse(l.taxCode());
            BigDecimal net = DocumentMath.toBase(l.netAmount(), rate);
            BigDecimal vat = DocumentMath.toBase(l.taxAmount(), rate);
            BigDecimal supply = DocumentMath.toBase(l.quantity().multiply(l.unitPrice()), rate);
            taxable.merge(code, net, BigDecimal::add);
            tax.merge(code, vat, BigDecimal::add);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("itemSeq", l.lineNo());
            item.put("itemCd", l.itemCode() != null ? l.itemCode() : "LINE" + l.lineNo());
            item.put("itemClsCd", settings.defaultItemClassCode());
            item.put("itemNm", l.description());
            item.put("bcd", null);
            item.put("pkgUnitCd", settings.defaultPackageUnit());
            item.put("pkg", l.quantity());
            item.put("qtyUnitCd", settings.defaultQuantityUnit());
            item.put("qty", l.quantity());
            item.put("prc", DocumentMath.toBase(l.unitPrice(), rate));
            item.put("splyAmt", supply);
            item.put("dcRt", l.discountPercent());
            item.put("dcAmt", supply.subtract(net));
            item.put("isrccCd", null);
            item.put("isrccNm", null);
            item.put("isrcRt", null);
            item.put("isrcAmt", null);
            item.put("taxTyCd", code.name());
            item.put("taxblAmt", net);
            item.put("taxAmt", vat);
            item.put("totAmt", net.add(vat));
            items.add(item);
        }
        BigDecimal totalTaxable = taxable.values().stream().reduce(Money.ZERO, BigDecimal::add);
        BigDecimal totalTax = tax.values().stream().reduce(Money.ZERO, BigDecimal::add);
        LocalDateTime now = LocalDateTime.now(NAIROBI);

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("tin", entity.taxPin());
        r.put("bhfId", settings.branchId());
        r.put("trdInvcNo", h.number());
        r.put("invcNo", etimsNumber);
        r.put("orgInvcNo", refund ? originalNumber : 0);
        r.put("custTin", customerPin);
        r.put("custNm", h.customerName());
        r.put("salesTyCd", "N");
        r.put("rcptTyCd", refund ? "R" : "S");
        r.put("pmtTyCd", "02");
        r.put("salesSttsCd", "02");
        r.put("cfmDt", now.format(DATE_TIME));
        r.put("salesDt", h.invoiceDate().format(DATE));
        r.put("stockRlsDt", null);
        r.put("cnclReqDt", null);
        r.put("cnclDt", null);
        r.put("rfdDt", refund ? now.format(DATE_TIME) : null);
        r.put("rfdRsnCd", refund ? "06" : null);
        r.put("totItemCnt", items.size());
        for (TaxCode t : TaxCode.values()) {
            r.put("taxblAmt" + t.name(), taxable.get(t));
        }
        for (TaxCode t : TaxCode.values()) {
            r.put("taxRt" + t.name(), t.percent());
        }
        for (TaxCode t : TaxCode.values()) {
            r.put("taxAmt" + t.name(), tax.get(t));
        }
        r.put("totTaxblAmt", totalTaxable);
        r.put("totTaxAmt", totalTax);
        r.put("totAmt", totalTaxable.add(totalTax));
        r.put("prchrAcptcYn", "N");
        r.put("remark", h.reference());
        r.put("regrId", "nexusprism");
        r.put("regrNm", "NexusPrism ERP");
        r.put("modrId", "nexusprism");
        r.put("modrNm", "NexusPrism ERP");
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("custTin", customerPin);
        receipt.put("custMblNo", null);
        receipt.put("rptNo", etimsNumber);
        receipt.put("trdeNm", entity.name());
        receipt.put("adrs", null);
        receipt.put("topMsg", entity.name());
        receipt.put("btmMsg", "Thank you");
        receipt.put("prchrAcptcYn", "N");
        r.put("receipt", receipt);
        r.put("itemList", items);
        return r;
    }

    // ------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------

    public record Submission(UUID id, UUID invoiceId, String invoiceNumber, String invoiceKind, LocalDate invoiceDate,
            String customerName, String mode, long etimsNumber, String status, int attempts, String lastError,
            Long receiptNumber, Long totalReceiptNumber, String internalData, String receiptSignature, String sdcId,
            String mrcNumber, OffsetDateTime signedAt, String verificationUrl, OffsetDateTime updatedAt) {
    }

    private static final String SELECT = """
            SELECT s.id, s.invoice_id, i.number AS invoice_number, i.kind AS invoice_kind, i.invoice_date,
                   c.name AS customer_name, s.mode, s.etims_number, s.status, s.attempts, s.last_error,
                   s.receipt_number, s.total_receipt_number, s.internal_data, s.receipt_signature, s.sdc_id,
                   s.mrc_number, s.signed_at, s.updated_at, le.tax_pin, st.branch_id, st.base_url
            FROM etims_submissions s
            JOIN sales_invoices i ON i.id = s.invoice_id
            JOIN customers c ON c.id = i.customer_id
            JOIN legal_entities le ON le.id = s.legal_entity_id
            LEFT JOIN etims_settings st ON st.legal_entity_id = s.legal_entity_id
            """;

    private Submission map(java.sql.ResultSet rs) throws java.sql.SQLException {
        String signature = rs.getString("receipt_signature");
        String mode = rs.getString("mode");
        String url = null;
        if ("OSCU".equals(mode) && signature != null) {
            // The receipt verification link that KRA's QR code encodes.
            String base = rs.getString("base_url") != null && rs.getString("base_url").contains("sbx")
                    ? "https://etims-sbx.kra.go.ke" : "https://etims.kra.go.ke";
            url = base + "/common/link/etims/receipt/indexEtimsReceiptData?Data="
                    + rs.getString("tax_pin") + rs.getString("branch_id") + signature;
        }
        return new Submission(rs.getObject("id", UUID.class), rs.getObject("invoice_id", UUID.class),
                rs.getString("invoice_number"), rs.getString("invoice_kind"),
                rs.getObject("invoice_date", LocalDate.class), rs.getString("customer_name"), mode,
                rs.getLong("etims_number"), rs.getString("status"), rs.getInt("attempts"), rs.getString("last_error"),
                (Long) rs.getObject("receipt_number"), (Long) rs.getObject("total_receipt_number"),
                rs.getString("internal_data"), signature, rs.getString("sdc_id"), rs.getString("mrc_number"),
                rs.getObject("signed_at", OffsetDateTime.class), url, rs.getObject("updated_at", OffsetDateTime.class));
    }

    public Submission get(UUID id) {
        return jdbc.sql(SELECT + " WHERE s.id = :id").param("id", id).query((rs, n) -> map(rs)).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "eTIMS submission not found"));
    }

    public Submission forInvoice(UUID invoiceId) {
        return jdbc.sql(SELECT + " WHERE s.invoice_id = :id").param("id", invoiceId).query((rs, n) -> map(rs))
                .optional().orElse(null);
    }

    public List<Submission> list(UUID entityId, String status) {
        return jdbc.sql(SELECT + """
                 WHERE s.legal_entity_id = :entity AND (CAST(:status AS text) IS NULL OR s.status = :status)
                 ORDER BY s.etims_number DESC LIMIT 500
                """)
                .param("entity", entityId)
                .param("status", status)
                .query((rs, n) -> map(rs))
                .list();
    }
}
