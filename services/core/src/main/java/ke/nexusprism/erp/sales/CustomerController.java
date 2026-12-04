package ke.nexusprism.erp.sales;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Customers are shared by all companies in the group. */
@RestController
@RequestMapping("/api/v1/sales/customers")
public class CustomerController {

    static final String COLUMNS = """
            c.id, c.code, c.name, c.kra_pin, c.email, c.phone, c.address, c.currency, c.payment_terms_days,
            c.internal_entity_id, c.is_active""";

    private final JdbcClient jdbc;
    private final AuditService audit;

    public CustomerController(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /**
     * All customers, with the balance they owe the given company (in its base currency)
     * when {@code entityId} is passed.
     */
    @GetMapping
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public List<CustomerWithBalance> list(@RequestParam(required = false) UUID entityId) {
        return jdbc.sql("""
                SELECT %s,
                       coalesce((SELECT sum(round((i.total - i.amount_paid - i.amount_credited) * i.exchange_rate, 2))
                                 FROM sales_invoices i
                                 WHERE i.customer_id = c.id AND i.legal_entity_id = :entity
                                   AND i.status = 'POSTED' AND i.kind = 'INVOICE'), 0) AS balance
                FROM customers c ORDER BY c.name
                """.formatted(COLUMNS))
                .param("entity", entityId)
                .query((rs, n) -> new CustomerWithBalance(map(rs), rs.getBigDecimal("balance")))
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public Customer get(@PathVariable UUID id) {
        return find(jdbc, id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public Customer create(@Valid @RequestBody CustomerInput request) {
        UUID id = jdbc.sql("""
                INSERT INTO customers (tenant_id, code, name, kra_pin, email, phone, address, currency,
                                       payment_terms_days, internal_entity_id)
                VALUES (:tenant, :code, :name, :pin, :email, :phone, :address, :currency, :terms, :internal)
                RETURNING id
                """)
                .param("tenant", TenantContext.require())
                .param("code", request.code().toUpperCase())
                .param("name", request.name().trim())
                .param("pin", upperOrNull(request.kraPin()))
                .param("email", request.email())
                .param("phone", request.phone())
                .param("address", request.address())
                .param("currency", currency(request.currency()))
                .param("terms", request.paymentTermsDays() == null ? 30 : request.paymentTermsDays())
                .param("internal", request.internalEntityId())
                .query(UUID.class)
                .single();
        audit.record(AuthenticatedUser.userId(), "CUSTOMER_CREATED", "customer", id,
                Map.of("code", request.code().toUpperCase(), "name", request.name()));
        return find(jdbc, id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public Customer update(@PathVariable UUID id, @Valid @RequestBody CustomerInput request) {
        int updated = jdbc.sql("""
                UPDATE customers SET name = :name, kra_pin = :pin, email = :email, phone = :phone,
                       address = :address, currency = :currency, payment_terms_days = :terms,
                       is_active = :active
                WHERE id = :id
                """)
                .param("id", id)
                .param("name", request.name().trim())
                .param("pin", upperOrNull(request.kraPin()))
                .param("email", request.email())
                .param("phone", request.phone())
                .param("address", request.address())
                .param("currency", currency(request.currency()))
                .param("terms", request.paymentTermsDays() == null ? 30 : request.paymentTermsDays())
                .param("active", request.isActive() == null || request.isActive())
                .update();
        if (updated == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Customer not found");
        }
        audit.record(AuthenticatedUser.userId(), "CUSTOMER_UPDATED", "customer", id, Map.of("name", request.name()));
        return find(jdbc, id);
    }

    static Customer find(JdbcClient jdbc, UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM customers c WHERE c.id = :id")
                .param("id", id)
                .query((rs, n) -> map(rs))
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Customer not found"));
    }

    private static Customer map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Customer(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getString("kra_pin"), rs.getString("email"), rs.getString("phone"), rs.getString("address"),
                rs.getString("currency"), rs.getInt("payment_terms_days"),
                rs.getObject("internal_entity_id", UUID.class), rs.getBoolean("is_active"));
    }

    private static String upperOrNull(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase();
    }

    private static String currency(String c) {
        return c == null || c.isBlank() ? "KES" : c.trim().toUpperCase();
    }

    public record Customer(UUID id, String code, String name, String kraPin, String email, String phone,
            String address, String currency, int paymentTermsDays, UUID internalEntityId, boolean isActive) {
    }

    public record CustomerWithBalance(Customer customer, BigDecimal balance) {
    }

    public record CustomerInput(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{2,20}") String code,
            @NotBlank String name,
            @Pattern(regexp = "^$|[A-Za-z0-9/-]{4,30}", message = "must be 4 to 30 letters, digits, / or -") String kraPin,
            @Email String email,
            String phone,
            String address,
            @Pattern(regexp = "^$|[A-Za-z]{3}") String currency,
            @Min(0) @Max(365) Integer paymentTermsDays,
            UUID internalEntityId,
            Boolean isActive) {
    }
}
