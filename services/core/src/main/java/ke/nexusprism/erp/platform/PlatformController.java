package ke.nexusprism.erp.platform;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Platform-operator endpoints. Guarded by the platform admin key (see PlatformAdminKeyFilter). */
@RestController
@RequestMapping("/api/v1/platform")
public class PlatformController {

    private final TenantProvisioningService provisioning;
    private final JdbcClient jdbc;

    private final ke.nexusprism.erp.licensing.LicenceService licences;

    public PlatformController(TenantProvisioningService provisioning, JdbcClient jdbc,
            ke.nexusprism.erp.licensing.LicenceService licences) {
        this.provisioning = provisioning;
        this.jdbc = jdbc;
        this.licences = licences;
    }

    public record TenantSummary(UUID id, String slug, String name, String countryCode, String baseCurrency,
            String status, String signupSource, String contactEmail, OffsetDateTime trialEndsAt,
            OffsetDateTime createdAt, long users, long companies, OffsetDateTime lastSignIn, String planCode,
            String billingCycle, String subscriptionStatus, java.time.LocalDate paidUntil, String customDomain) {
    }

    /** Every workspace, newest first, with where it came from and how much it is used. */
    @GetMapping("/tenants")
    public List<TenantSummary> tenants() {
        return jdbc.sql("SELECT * FROM platform_tenant_summaries()").query(TenantSummary.class).list();
    }

    /** Suspends a workspace: nobody can sign in to it until it is reactivated. */
    @PostMapping("/tenants/{id}/suspend")
    public TenantSummary suspend(@PathVariable UUID id) {
        return setStatus(id, "SUSPENDED");
    }

    @PostMapping("/tenants/{id}/activate")
    public TenantSummary activate(@PathVariable UUID id) {
        return setStatus(id, "ACTIVE");
    }

    public record Domain(String domain) {
    }

    /** Sets the workspace's own domain, once its DNS points at this server; empty removes it. */
    @PutMapping("/tenants/{id}/domain")
    public TenantSummary setDomain(@PathVariable UUID id, @RequestBody Domain request) {
        String domain = request.domain() == null ? "" : request.domain().trim().toLowerCase();
        if (!domain.isEmpty() && !domain.matches("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "That is not a domain name, e.g. erp.example.co.ke");
        }
        Boolean done;
        try {
            done = jdbc.sql("SELECT platform_set_tenant_domain(:id, :domain)")
                    .param("id", id).param("domain", domain).query(Boolean.class).optional().orElse(null);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "Another workspace already uses " + domain);
        }
        if (!Boolean.TRUE.equals(done)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Workspace not found");
        }
        return tenants().stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
    }

    private TenantSummary setStatus(UUID id, String status) {
        Boolean done = jdbc.sql("SELECT platform_set_tenant_status(:id, :status)")
                .param("id", id).param("status", status).query(Boolean.class).optional().orElse(null);
        if (!Boolean.TRUE.equals(done)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Workspace not found");
        }
        return tenants().stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
    }

    @PostMapping("/tenants")
    @ResponseStatus(HttpStatus.CREATED)
    public TenantProvisioningService.ProvisionedTenant provision(@Valid @RequestBody ProvisionTenant request) {
        if (licences.onPremise()) {
            var licence = licences.status().licence();
            int allowed = licence == null ? 1 : licence.maxWorkspaces();
            if (tenants().size() >= allowed) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "This installation's licence allows " + allowed
                        + (allowed == 1 ? " workspace" : " workspaces") + ". Ask Pollux for a licence with more.");
            }
        }
        return provisioning.provision(request);
    }

    public record ProvisionTenant(
            @NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9-]{1,62}") String slug,
            @NotBlank String name,
            @NotBlank @Pattern(regexp = "[A-Za-z]{3}") String baseCurrency,
            @NotBlank @Pattern(regexp = "[A-Za-z]{2}") String countryCode,
            @Min(1) @Max(12) int fiscalYearStartMonth,
            @NotNull @Valid FirstLegalEntity legalEntity,
            @NotNull @Valid FirstAdmin admin) {
    }

    public record FirstLegalEntity(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{2,20}") String code,
            @NotBlank String name,
            String taxPin) {
    }

    public record FirstAdmin(
            @NotBlank @Email String email,
            @NotBlank String fullName,
            @NotBlank @Size(min = 12, max = 128) String password) {
    }
}
