package ke.nexusprism.erp.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Stock on hand, movements, serials, reels, goods received notes and stock documents. */
@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryController {

    private final JdbcClient jdbc;
    private final GoodsReceiptService receipts;
    private final StockDocumentService documents;

    public InventoryController(JdbcClient jdbc, GoodsReceiptService receipts, StockDocumentService documents) {
        this.jdbc = jdbc;
        this.receipts = receipts;
        this.documents = documents;
    }

    // ------------------------------------------------------------------------------------
    // Stock on hand and movements
    // ------------------------------------------------------------------------------------

    public record StockRow(UUID itemId, String itemCode, String itemName, String unit, String tracking,
            String category, UUID warehouseId, String warehouseCode, String warehouseName, BigDecimal quantity,
            BigDecimal value, BigDecimal averageCost, BigDecimal reorderLevel) {
    }

    @GetMapping("/stock")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public List<StockRow> stock(@RequestParam UUID entityId, @RequestParam(required = false) UUID warehouseId,
            @RequestParam(required = false) UUID itemId) {
        return jdbc.sql("""
                SELECT i.id AS item_id, i.code AS item_code, i.name AS item_name, i.unit, i.tracking, i.category,
                       w.id AS warehouse_id, w.code AS warehouse_code, w.name AS warehouse_name, b.quantity, b.value,
                       round(b.value / b.quantity, 4) AS average_cost, i.reorder_level
                FROM stock_balances b
                JOIN items i ON i.id = b.item_id
                JOIN warehouses w ON w.id = b.warehouse_id
                WHERE b.legal_entity_id = :entity AND b.quantity > 0
                  AND (CAST(:warehouse AS uuid) IS NULL OR b.warehouse_id = :warehouse)
                  AND (CAST(:item AS uuid) IS NULL OR b.item_id = :item)
                ORDER BY i.code, w.code
                """)
                .param("entity", entityId)
                .param("warehouse", warehouseId)
                .param("item", itemId)
                .query(StockRow.class)
                .list();
    }

    public record MoveRow(long id, LocalDate moveDate, String kind, String itemCode, String itemName, String unit,
            String warehouseCode, BigDecimal quantity, BigDecimal value, String documentNumber, UUID goodsReceiptId,
            UUID stockDocumentId, String projectNumber, String serial, String reelNumber, OffsetDateTime createdAt) {
    }

    @GetMapping("/moves")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public List<MoveRow> moves(@RequestParam UUID entityId, @RequestParam(required = false) UUID itemId,
            @RequestParam(required = false) UUID warehouseId, @RequestParam(required = false) UUID projectId,
            @RequestParam(required = false) UUID serialId, @RequestParam(defaultValue = "300") int limit) {
        return jdbc.sql("""
                SELECT m.id, m.move_date, m.kind, i.code AS item_code, i.name AS item_name, i.unit,
                       w.code AS warehouse_code, m.quantity, m.value, coalesce(g.number, d.number) AS document_number,
                       m.goods_receipt_id, m.stock_document_id, p.number AS project_number, s.serial,
                       r.reel_number, m.created_at
                FROM stock_moves m
                JOIN items i ON i.id = m.item_id
                JOIN warehouses w ON w.id = m.warehouse_id
                LEFT JOIN goods_receipts g ON g.id = m.goods_receipt_id
                LEFT JOIN stock_documents d ON d.id = m.stock_document_id
                LEFT JOIN projects p ON p.id = m.project_id
                LEFT JOIN serial_numbers s ON s.id = m.serial_id
                LEFT JOIN cable_reels r ON r.id = m.reel_id
                WHERE m.legal_entity_id = :entity
                  AND (CAST(:item AS uuid) IS NULL OR m.item_id = :item)
                  AND (CAST(:warehouse AS uuid) IS NULL OR m.warehouse_id = :warehouse)
                  AND (CAST(:project AS uuid) IS NULL OR m.project_id = :project)
                  AND (CAST(:serial AS uuid) IS NULL OR m.serial_id = :serial)
                ORDER BY m.move_date DESC, m.id DESC
                LIMIT :limit
                """)
                .param("entity", entityId)
                .param("item", itemId)
                .param("warehouse", warehouseId)
                .param("project", projectId)
                .param("serial", serialId)
                .param("limit", Math.min(Math.max(limit, 1), 2000))
                .query(MoveRow.class)
                .list();
    }

    // ------------------------------------------------------------------------------------
    // Serials and reels
    // ------------------------------------------------------------------------------------

    public record SerialView(UUID id, UUID itemId, String itemCode, String itemName, String serial,
            String macAddress, String imei, String status, UUID warehouseId, String warehouseCode, UUID projectId,
            String projectNumber, BigDecimal unitCost, LocalDate receivedAt, LocalDate issuedAt) {
    }

    @GetMapping("/serials")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public List<SerialView> serials(@RequestParam UUID entityId, @RequestParam(required = false) String q,
            @RequestParam(required = false) UUID itemId, @RequestParam(required = false) UUID warehouseId,
            @RequestParam(required = false) String status) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toUpperCase() + "%";
        return jdbc.sql("""
                SELECT s.id, s.item_id, i.code AS item_code, i.name AS item_name, s.serial, s.mac_address, s.imei,
                       s.status, s.warehouse_id, w.code AS warehouse_code, s.project_id, p.number AS project_number,
                       s.unit_cost, s.received_at, s.issued_at
                FROM serial_numbers s
                JOIN items i ON i.id = s.item_id
                LEFT JOIN warehouses w ON w.id = s.warehouse_id
                LEFT JOIN projects p ON p.id = s.project_id
                WHERE s.legal_entity_id = :entity
                  AND (CAST(:like AS text) IS NULL OR upper(s.serial) LIKE :like OR upper(coalesce(s.mac_address, '')) LIKE :like
                       OR upper(coalesce(s.imei, '')) LIKE :like)
                  AND (CAST(:item AS uuid) IS NULL OR s.item_id = :item)
                  AND (CAST(:warehouse AS uuid) IS NULL OR s.warehouse_id = :warehouse)
                  AND (CAST(:status AS text) IS NULL OR s.status = :status)
                ORDER BY i.code, s.serial
                LIMIT 1000
                """)
                .param("entity", entityId)
                .param("like", like)
                .param("item", itemId)
                .param("warehouse", warehouseId)
                .param("status", status)
                .query(SerialView.class)
                .list();
    }

    public record ReelView(UUID id, UUID itemId, String itemCode, String itemName, String reelNumber,
            UUID warehouseId, String warehouseCode, BigDecimal initialLength, BigDecimal remaining,
            LocalDate receivedAt) {
    }

    @GetMapping("/reels")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public List<ReelView> reels(@RequestParam UUID entityId, @RequestParam(required = false) UUID itemId,
            @RequestParam(required = false) UUID warehouseId, @RequestParam(defaultValue = "false") boolean includeEmpty) {
        return jdbc.sql("""
                SELECT r.id, r.item_id, i.code AS item_code, i.name AS item_name, r.reel_number, r.warehouse_id,
                       w.code AS warehouse_code, r.initial_length, r.remaining, r.received_at
                FROM cable_reels r
                JOIN items i ON i.id = r.item_id
                JOIN warehouses w ON w.id = r.warehouse_id
                WHERE r.legal_entity_id = :entity
                  AND (CAST(:item AS uuid) IS NULL OR r.item_id = :item)
                  AND (CAST(:warehouse AS uuid) IS NULL OR r.warehouse_id = :warehouse)
                  AND (:empty OR r.remaining > 0)
                ORDER BY i.code, r.reel_number
                """)
                .param("entity", entityId)
                .param("item", itemId)
                .param("warehouse", warehouseId)
                .param("empty", includeEmpty)
                .query(ReelView.class)
                .list();
    }

    // ------------------------------------------------------------------------------------
    // Goods received notes
    // ------------------------------------------------------------------------------------

    public record ReceiptHeader(UUID id, String number, UUID supplierId, String supplierName, UUID purchaseOrderId,
            String purchaseOrderNumber, UUID warehouseId, String warehouseCode, LocalDate receiptDate,
            String deliveryNote, String notes, BigDecimal totalValue, UUID journalEntryId, OffsetDateTime createdAt) {
    }

    public record ReceiptLine(int lineNo, Long purchaseOrderLineId, UUID itemId, String itemCode, String itemName,
            String unit, BigDecimal quantity, BigDecimal unitCost, BigDecimal value) {
    }

    public record Receipt(ReceiptHeader header, List<ReceiptLine> lines, List<MoveRow> moves) {
    }

    private static final String RECEIPT_SQL = """
            SELECT g.id, g.number, g.supplier_id, s.name AS supplier_name, g.purchase_order_id,
                   po.number AS purchase_order_number, g.warehouse_id, w.code AS warehouse_code, g.receipt_date,
                   g.delivery_note, g.notes, g.total_value, g.journal_entry_id, g.created_at
            FROM goods_receipts g
            JOIN suppliers s ON s.id = g.supplier_id
            JOIN warehouses w ON w.id = g.warehouse_id
            LEFT JOIN purchase_orders po ON po.id = g.purchase_order_id
            """;

    @GetMapping("/receipts")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public List<ReceiptHeader> receipts(@RequestParam UUID entityId,
            @RequestParam(required = false) UUID purchaseOrderId) {
        return jdbc.sql(RECEIPT_SQL + """
                WHERE g.legal_entity_id = :entity
                  AND (CAST(:po AS uuid) IS NULL OR g.purchase_order_id = :po)
                ORDER BY g.receipt_date DESC, g.number DESC
                """)
                .param("entity", entityId)
                .param("po", purchaseOrderId)
                .query(ReceiptHeader.class)
                .list();
    }

    @GetMapping("/receipts/{id}")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public Receipt receipt(@PathVariable UUID id) {
        var header = jdbc.sql(RECEIPT_SQL + " WHERE g.id = :id")
                .param("id", id)
                .query(ReceiptHeader.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Goods received note not found"));
        var lines = jdbc.sql("""
                SELECT l.line_no, l.purchase_order_line_id, l.item_id, i.code AS item_code, i.name AS item_name, i.unit,
                       l.quantity, l.unit_cost, l.value
                FROM goods_receipt_lines l JOIN items i ON i.id = l.item_id
                WHERE l.goods_receipt_id = :id ORDER BY l.line_no
                """)
                .param("id", id)
                .query(ReceiptLine.class)
                .list();
        return new Receipt(header, lines, movesOf("goods_receipt_id", id));
    }

    public record ReceiptRequest(@NotNull UUID entityId, UUID purchaseOrderId, UUID supplierId,
            @NotNull UUID warehouseId, LocalDate receiptDate, String deliveryNote, String notes,
            List<GoodsReceiptService.LineInput> lines) {
    }

    @PostMapping("/receipts")
    @PreAuthorize("hasAuthority('inventory.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Receipt receive(@Valid @RequestBody ReceiptRequest r) {
        UUID id = receipts.receive(new GoodsReceiptService.ReceiptInput(r.entityId(), r.purchaseOrderId(),
                r.supplierId(), r.warehouseId(), r.receiptDate(), r.deliveryNote(), r.notes(), r.lines()));
        return receipt(id);
    }

    /** What is still to arrive on a purchase order, line by line. */
    @GetMapping("/orders/{purchaseOrderId}/lines")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public List<GoodsReceiptService.OrderLine> orderLines(@PathVariable UUID purchaseOrderId) {
        return receipts.orderLines(purchaseOrderId);
    }

    // ------------------------------------------------------------------------------------
    // Issues, returns, transfers and adjustments
    // ------------------------------------------------------------------------------------

    public record DocumentHeader(UUID id, String number, String kind, LocalDate docDate, UUID warehouseId,
            String warehouseCode, UUID toWarehouseId, String toWarehouseCode, UUID projectId, String projectNumber,
            UUID salesInvoiceId, String salesInvoiceNumber, UUID accountId, String accountCode, String reference,
            String notes, BigDecimal totalValue, UUID journalEntryId, OffsetDateTime createdAt) {
    }

    public record DocumentLine(int lineNo, UUID itemId, String itemCode, String itemName, String unit,
            BigDecimal quantity, BigDecimal unitCost, BigDecimal value, String reelNumber) {
    }

    public record Document(DocumentHeader header, List<DocumentLine> lines, List<MoveRow> moves) {
    }

    private static final String DOCUMENT_SQL = """
            SELECT d.id, d.number, d.kind, d.doc_date, d.warehouse_id, w.code AS warehouse_code, d.to_warehouse_id,
                   tw.code AS to_warehouse_code, d.project_id, p.number AS project_number, d.sales_invoice_id,
                   si.number AS sales_invoice_number, d.account_id, a.code AS account_code, d.reference, d.notes,
                   d.total_value, d.journal_entry_id, d.created_at
            FROM stock_documents d
            JOIN warehouses w ON w.id = d.warehouse_id
            LEFT JOIN warehouses tw ON tw.id = d.to_warehouse_id
            LEFT JOIN projects p ON p.id = d.project_id
            LEFT JOIN sales_invoices si ON si.id = d.sales_invoice_id
            LEFT JOIN accounts a ON a.id = d.account_id
            """;

    @GetMapping("/documents")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public List<DocumentHeader> documents(@RequestParam UUID entityId, @RequestParam(required = false) String kind,
            @RequestParam(required = false) UUID projectId) {
        return jdbc.sql(DOCUMENT_SQL + """
                WHERE d.legal_entity_id = :entity
                  AND (CAST(:kind AS text) IS NULL OR d.kind = :kind)
                  AND (CAST(:project AS uuid) IS NULL OR d.project_id = :project)
                ORDER BY d.doc_date DESC, d.number DESC
                LIMIT 500
                """)
                .param("entity", entityId)
                .param("kind", kind)
                .param("project", projectId)
                .query(DocumentHeader.class)
                .list();
    }

    @GetMapping("/documents/{id}")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public Document document(@PathVariable UUID id) {
        var header = jdbc.sql(DOCUMENT_SQL + " WHERE d.id = :id")
                .param("id", id)
                .query(DocumentHeader.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Stock document not found"));
        var lines = jdbc.sql("""
                SELECT l.line_no, l.item_id, i.code AS item_code, i.name AS item_name, i.unit, l.quantity, l.unit_cost,
                       l.value, r.reel_number
                FROM stock_document_lines l JOIN items i ON i.id = l.item_id
                LEFT JOIN cable_reels r ON r.id = l.reel_id
                WHERE l.stock_document_id = :id ORDER BY l.line_no
                """)
                .param("id", id)
                .query(DocumentLine.class)
                .list();
        return new Document(header, lines, movesOf("stock_document_id", id));
    }

    public record DocumentRequest(@NotNull UUID entityId, String kind, LocalDate date, @NotNull UUID warehouseId,
            UUID toWarehouseId, UUID projectId, UUID salesInvoiceId, UUID accountId, String reference, String notes,
            List<StockDocumentService.LineInput> lines) {
    }

    @PostMapping("/documents")
    @PreAuthorize("hasAuthority('inventory.manage') or hasAuthority('inventory.adjust')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Document post(@Valid @RequestBody DocumentRequest r) {
        // Adjustments change the value of stock outright, so they need their own permission.
        String needed = "ADJUSTMENT".equals(r.kind()) ? "inventory.adjust" : "inventory.manage";
        boolean allowed = SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals(needed));
        if (!allowed) {
            throw new AccessDeniedException("Needs " + needed);
        }
        UUID id = documents.post(new StockDocumentService.DocumentInput(r.entityId(), r.kind(), r.date(),
                r.warehouseId(), r.toWarehouseId(), r.projectId(), r.salesInvoiceId(), r.accountId(), r.reference(),
                r.notes(), r.lines()));
        return document(id);
    }

    // ------------------------------------------------------------------------------------
    // Received not billed
    // ------------------------------------------------------------------------------------

    public record GrniRow(UUID supplierId, String supplierName, UUID purchaseOrderId, String purchaseOrderNumber,
            BigDecimal received, BigDecimal billed, BigDecimal balance) {
    }

    /**
     * What the "goods received not invoiced" account holds, by supplier and purchase order:
     * received at order price less billed. A balance is stock awaiting its bill, or a price
     * difference between the order and the bill.
     */
    @GetMapping("/reports/received-not-billed")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public List<GrniRow> receivedNotBilled(@RequestParam UUID entityId) {
        return jdbc.sql("""
                WITH grni AS (
                    SELECT a.id FROM accounts a WHERE a.legal_entity_id = :entity AND a.system_key = 'GRNI'
                ), movements AS (
                    SELECT g.supplier_id, g.purchase_order_id, sum(jl.credit - jl.debit) AS received, 0 AS billed
                    FROM goods_receipts g
                    JOIN journal_lines jl ON jl.entry_id = g.journal_entry_id
                    WHERE g.legal_entity_id = :entity AND jl.account_id IN (SELECT id FROM grni)
                    GROUP BY 1, 2
                    UNION ALL
                    SELECT b.supplier_id, b.purchase_order_id, 0, sum(jl.debit - jl.credit)
                    FROM supplier_bills b
                    JOIN journal_lines jl ON jl.entry_id = b.journal_entry_id
                    WHERE b.legal_entity_id = :entity AND b.status = 'POSTED' AND jl.account_id IN (SELECT id FROM grni)
                    GROUP BY 1, 2
                )
                SELECT m.supplier_id, s.name AS supplier_name, m.purchase_order_id, po.number AS purchase_order_number,
                       sum(m.received) AS received, sum(m.billed) AS billed, sum(m.received) - sum(m.billed) AS balance
                FROM movements m
                JOIN suppliers s ON s.id = m.supplier_id
                LEFT JOIN purchase_orders po ON po.id = m.purchase_order_id
                GROUP BY m.supplier_id, s.name, m.purchase_order_id, po.number
                HAVING sum(m.received) <> sum(m.billed)
                ORDER BY s.name, po.number NULLS LAST
                """)
                .param("entity", entityId)
                .query(GrniRow.class)
                .list();
    }

    private List<MoveRow> movesOf(String column, UUID id) {
        return jdbc.sql("""
                SELECT m.id, m.move_date, m.kind, i.code AS item_code, i.name AS item_name, i.unit,
                       w.code AS warehouse_code, m.quantity, m.value, NULL AS document_number, m.goods_receipt_id,
                       m.stock_document_id, p.number AS project_number, s.serial, r.reel_number, m.created_at
                FROM stock_moves m
                JOIN items i ON i.id = m.item_id
                JOIN warehouses w ON w.id = m.warehouse_id
                LEFT JOIN projects p ON p.id = m.project_id
                LEFT JOIN serial_numbers s ON s.id = m.serial_id
                LEFT JOIN cable_reels r ON r.id = m.reel_id
                WHERE m.%s = :id ORDER BY m.id
                """.formatted(column))
                .param("id", id)
                .query(MoveRow.class)
                .list();
    }
}
