package ke.nexusprism.erp.projects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test and calibration certificates. A draft is filled in from the tester's or calibrator's
 * results; issuing it locks it, works out the overall result, and for cable tests marks each
 * link in the port schedule passed or failed.
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/certificates")
public class CertificateController {

    static final Set<String> KINDS = Set.of("CABLE_TEST", "CALIBRATION", "COMMISSIONING", "OTHER");

    private final JdbcClient jdbc;
    private final SequenceService sequences;
    private final AuditService audit;

    public CertificateController(JdbcClient jdbc, SequenceService sequences, AuditService audit) {
        this.jdbc = jdbc;
        this.sequences = sequences;
        this.audit = audit;
    }

    public record Header(UUID id, UUID projectId, String number, String kind, String title, String subject,
            String standard, String instrument, String instrumentSerial, LocalDate instrumentCalibratedUntil,
            LocalDate testedOn, String testedBy, String result, String status, String notes, OffsetDateTime issuedAt,
            String issuedByName, int points, int failures) {
    }

    public record Result(int lineNo, UUID linkId, String linkLabel, String point, BigDecimal reference,
            BigDecimal asFound, BigDecimal asLeft, BigDecimal tolerance, String unit, BigDecimal lengthM,
            BigDecimal marginDb, boolean passed, String remark) {
    }

    public record Certificate(Header header, List<Result> results) {
    }

    public record ResultInput(UUID linkId, String point, BigDecimal reference, BigDecimal asFound, BigDecimal asLeft,
            BigDecimal tolerance, String unit, BigDecimal lengthM, BigDecimal marginDb, Boolean passed, String remark) {
    }

    public record CertificateRequest(@NotBlank String kind, @NotBlank String title, String subject, String standard,
            String instrument, String instrumentSerial, LocalDate instrumentCalibratedUntil, @NotNull LocalDate testedOn,
            @NotBlank String testedBy, String notes, List<ResultInput> results) {
    }

    static final String HEADER_SQL = """
            SELECT c.id, c.project_id, c.number, c.kind, c.title, c.subject, c.standard, c.instrument,
                   c.instrument_serial, c.instrument_calibrated_until, c.tested_on, c.tested_by, c.result, c.status,
                   c.notes, c.issued_at, u.full_name AS issued_by_name,
                   (SELECT count(*) FROM test_results r WHERE r.certificate_id = c.id) AS points,
                   (SELECT count(*) FROM test_results r WHERE r.certificate_id = c.id AND NOT r.passed) AS failures
            FROM test_certificates c LEFT JOIN users u ON u.id = c.issued_by
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public List<Header> list(@PathVariable UUID projectId) {
        Delivery.project(jdbc, projectId);
        return jdbc.sql(HEADER_SQL + " WHERE c.project_id = :id ORDER BY c.tested_on DESC, c.number DESC")
                .param("id", projectId)
                .query(Header.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public Certificate get(@PathVariable UUID projectId, @PathVariable UUID id) {
        return certificate(projectId, id);
    }

    Certificate certificate(UUID projectId, UUID id) {
        Header h = jdbc.sql(HEADER_SQL + " WHERE c.id = :id AND c.project_id = :project")
                .param("id", id)
                .param("project", projectId)
                .query(Header.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Certificate not found on this project"));
        List<Result> results = jdbc.sql("""
                SELECT r.line_no, r.link_id, l.label AS link_label, r.point, r.reference, r.as_found, r.as_left,
                       r.tolerance, r.unit, r.length_m, r.margin_db, r.passed, r.remark
                FROM test_results r LEFT JOIN build_links l ON l.id = r.link_id
                WHERE r.certificate_id = :id ORDER BY r.line_no
                """)
                .param("id", id)
                .query(Result.class)
                .list();
        return new Certificate(h, results);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Certificate create(@PathVariable UUID projectId, @Valid @RequestBody CertificateRequest r) {
        var p = Delivery.project(jdbc, projectId);
        validate(r);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO test_certificates (id, tenant_id, legal_entity_id, project_id, number, kind, title, subject,
                    standard, instrument, instrument_serial, instrument_calibrated_until, tested_on, tested_by, notes)
                VALUES (:id, :tenant, :entity, :project, :number, :kind, :title, :subject, :standard, :instrument,
                    :serial, :calibrated, :testedOn, :testedBy, :notes)
                """)
                .params(headerParams(r))
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", p.legalEntityId())
                .param("project", projectId)
                .param("number", sequences.next(p.legalEntityId(), "CERT"))
                .update();
        saveResults(projectId, p.legalEntityId(), id, r.results());
        return certificate(projectId, id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Certificate update(@PathVariable UUID projectId, @PathVariable UUID id,
            @Valid @RequestBody CertificateRequest r) {
        Header h = requireDraft(projectId, id);
        validate(r);
        jdbc.sql("""
                UPDATE test_certificates SET kind = :kind, title = :title, subject = :subject, standard = :standard,
                       instrument = :instrument, instrument_serial = :serial, instrument_calibrated_until = :calibrated,
                       tested_on = :testedOn, tested_by = :testedBy, notes = :notes
                WHERE id = :id
                """)
                .params(headerParams(r))
                .param("id", id)
                .update();
        jdbc.sql("DELETE FROM test_results WHERE certificate_id = :id").param("id", id).update();
        saveResults(projectId, Delivery.project(jdbc, projectId).legalEntityId(), h.id(), r.results());
        return certificate(projectId, id);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public void delete(@PathVariable UUID projectId, @PathVariable UUID id) {
        requireDraft(projectId, id);
        jdbc.sql("DELETE FROM test_certificates WHERE id = :id").param("id", id).update();
    }

    /** Issues the certificate: it is locked, and cable links take their test result. */
    @PostMapping("/{id}/issue")
    @PreAuthorize("hasAuthority('projects.approve')")
    @Transactional
    public Certificate issue(@PathVariable UUID projectId, @PathVariable UUID id) {
        Header h = requireDraft(projectId, id);
        if (h.points() == 0) {
            throw Delivery.unprocessable("Enter at least one result before issuing " + h.number());
        }
        if (h.instrumentCalibratedUntil() != null && h.instrumentCalibratedUntil().isBefore(h.testedOn())) {
            throw Delivery.unprocessable("The instrument's calibration had expired on the test date");
        }
        String result = h.failures() > 0 ? "FAIL" : "PASS";
        jdbc.sql("""
                UPDATE test_certificates SET status = 'ISSUED', result = :result, issued_at = now(), issued_by = :user
                WHERE id = :id
                """)
                .param("result", result)
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("id", id)
                .update();
        jdbc.sql("""
                UPDATE build_links l SET status = CASE WHEN r.passed THEN 'PASSED' ELSE 'FAILED' END,
                       certificate_id = :id
                FROM test_results r
                WHERE r.certificate_id = :id AND r.link_id = l.id
                """)
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "CERTIFICATE_ISSUED", "test_certificate", id,
                Map.of("number", h.number(), "result", result));
        return certificate(projectId, id);
    }

    private void saveResults(UUID projectId, UUID entityId, UUID certificateId, List<ResultInput> results) {
        int lineNo = 0;
        for (ResultInput r : results == null ? List.<ResultInput>of() : results) {
            lineNo++;
            String point = Delivery.blankToNull(r.point());
            if (r.linkId() != null) {
                String label = jdbc.sql("SELECT label FROM build_links WHERE id = :id AND project_id = :project")
                        .param("id", r.linkId()).param("project", projectId).query(String.class).optional()
                        .orElseThrow(() -> Delivery.unprocessable("That link is not in this project's port schedule"));
                point = point == null ? label : point;
            }
            if (point == null) {
                throw Delivery.unprocessable("Result " + lineNo + ": say what was tested");
            }
            Boolean passed = r.passed();
            if (r.reference() != null && r.asLeft() != null && r.tolerance() != null) {
                passed = r.asLeft().subtract(r.reference()).abs().compareTo(r.tolerance().abs()) <= 0;
            } else if (r.marginDb() != null && passed == null) {
                passed = r.marginDb().signum() >= 0;
            }
            if (passed == null) {
                throw Delivery.unprocessable(point + ": say whether it passed");
            }
            jdbc.sql("""
                    INSERT INTO test_results (tenant_id, legal_entity_id, certificate_id, line_no, link_id, point,
                        reference, as_found, as_left, tolerance, unit, length_m, margin_db, passed, remark)
                    VALUES (:tenant, :entity, :cert, :lineNo, :link, :point, :reference, :asFound, :asLeft, :tolerance,
                        :unit, :length, :margin, :passed, :remark)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", entityId)
                    .param("cert", certificateId)
                    .param("lineNo", lineNo)
                    .param("link", r.linkId())
                    .param("point", point)
                    .param("reference", r.reference())
                    .param("asFound", r.asFound())
                    .param("asLeft", r.asLeft())
                    .param("tolerance", r.tolerance())
                    .param("unit", Delivery.blankToNull(r.unit()))
                    .param("length", r.lengthM())
                    .param("margin", r.marginDb())
                    .param("passed", passed)
                    .param("remark", Delivery.blankToNull(r.remark()))
                    .update();
        }
    }

    private Header requireDraft(UUID projectId, UUID id) {
        Header h = certificate(projectId, id).header();
        if (!h.status().equals("DRAFT")) {
            throw Delivery.unprocessable(h.number() + " has been issued and cannot change");
        }
        return h;
    }

    private static void validate(CertificateRequest r) {
        if (!KINDS.contains(r.kind())) {
            throw Delivery.unprocessable("Unknown certificate kind " + r.kind());
        }
    }

    private static Map<String, Object> headerParams(CertificateRequest r) {
        var m = new java.util.HashMap<String, Object>();
        m.put("kind", r.kind());
        m.put("title", r.title().trim());
        m.put("subject", Delivery.blankToNull(r.subject()));
        m.put("standard", Delivery.blankToNull(r.standard()));
        m.put("instrument", Delivery.blankToNull(r.instrument()));
        m.put("serial", Delivery.blankToNull(r.instrumentSerial()));
        m.put("calibrated", r.instrumentCalibratedUntil());
        m.put("testedOn", r.testedOn());
        m.put("testedBy", r.testedBy().trim());
        m.put("notes", Delivery.blankToNull(r.notes()));
        return m;
    }
}
