package ke.nexusprism.erp.branding;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.billing.SubscriptionService;
import ke.nexusprism.erp.entities.LogoImages;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A workspace's own name, colour and logo, shown in the app and on its sign-in page in place of
 * NexusPrism's. Plans that allow white-label can also hide "Powered by NexusPrism".
 */
@RestController
@RequestMapping("/api/v1/branding")
public class BrandingController {

    private final JdbcClient jdbc;
    private final SubscriptionService subscriptions;
    private final AuditService audit;

    private final ke.nexusprism.erp.licensing.LicenceService licences;

    public BrandingController(JdbcClient jdbc, SubscriptionService subscriptions, AuditService audit,
            ke.nexusprism.erp.licensing.LicenceService licences) {
        this.licences = licences;
        this.jdbc = jdbc;
        this.subscriptions = subscriptions;
        this.audit = audit;
    }

    /**
     * @param hidePoweredBy        whether "Powered by NexusPrism" is hidden now (asked for, and the plan allows it)
     * @param whiteLabelAllowed    whether the workspace's plan allows hiding it
     * @param hidePoweredByWanted  what the workspace asked for
     */
    public record Branding(String slug, String name, String appName, String primaryColor, boolean hasLogo,
            OffsetDateTime logoUpdatedAt, boolean hidePoweredBy, boolean hidePoweredByWanted,
            boolean whiteLabelAllowed, String customDomain) {
    }

    record Row(String appName, String primaryColor, boolean hasLogo, OffsetDateTime logoUpdatedAt,
            boolean hidePoweredBy) {
    }

    record Tenant(String slug, String name, String customDomain) {
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public Branding branding() {
        UUID tenant = TenantContext.require();
        Tenant t = jdbc.sql("SELECT slug, name, custom_domain FROM tenants WHERE id = :id").param("id", tenant)
                .query(Tenant.class).single();
        Row row = jdbc.sql("""
                SELECT app_name, primary_color, logo IS NOT NULL AS has_logo,
                       CASE WHEN logo IS NOT NULL THEN updated_at END AS logo_updated_at, hide_powered_by
                FROM tenant_branding
                """).query(Row.class).optional().orElse(new Row(null, null, false, null, false));
        boolean allowed = subscriptions.current().plan().whiteLabel();
        return new Branding(t.slug(), t.name(), row.appName(), row.primaryColor(), row.hasLogo(), row.logoUpdatedAt(),
                row.hidePoweredBy() && allowed, row.hidePoweredBy(), allowed, t.customDomain());
    }

    public record BrandingRequest(@Size(max = 40) String appName,
            @Pattern(regexp = "^$|#[0-9A-Fa-f]{6}", message = "must be a colour such as #1a7f5a") String primaryColor,
            boolean hidePoweredBy) {
    }

    @PutMapping
    @PreAuthorize("hasAuthority('entities.manage')")
    @Transactional
    public Branding save(@Valid @RequestBody BrandingRequest r) {
        String name = r.appName() == null || r.appName().isBlank() ? null : r.appName().trim();
        String color = r.primaryColor() == null || r.primaryColor().isBlank() ? null : r.primaryColor().toLowerCase();
        if (color != null && luminance(color) > 0.45) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "This colour is too light for white text on buttons. Pick a darker one");
        }
        if (r.hidePoweredBy() && !subscriptions.current().plan().whiteLabel()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Hiding \"Powered by NexusPrism\" needs a plan with white-label, such as Enterprise");
        }
        jdbc.sql("""
                INSERT INTO tenant_branding (tenant_id, app_name, primary_color, hide_powered_by)
                VALUES (:tenant, :name, :color, :hide)
                ON CONFLICT (tenant_id) DO UPDATE SET app_name = EXCLUDED.app_name,
                    primary_color = EXCLUDED.primary_color, hide_powered_by = EXCLUDED.hide_powered_by
                """).param("tenant", TenantContext.require()).param("name", name).param("color", color)
                .param("hide", r.hidePoweredBy()).update();
        Map<String, Object> details = new HashMap<>();
        details.put("appName", name == null ? "" : name);
        details.put("primaryColor", color == null ? "" : color);
        details.put("hidePoweredBy", r.hidePoweredBy());
        audit.record(AuthenticatedUser.userId(), "BRANDING_CHANGED", "tenant", TenantContext.require(), details);
        return branding();
    }

    /** Relative luminance (WCAG), 0 for black to 1 for white. */
    static double luminance(String hex) {
        int n = Integer.parseInt(hex.substring(1), 16);
        double[] c = {(n >> 16) & 255, (n >> 8) & 255, n & 255};
        for (int i = 0; i < 3; i++) {
            double s = c[i] / 255;
            c[i] = s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
    }

    /** The workspace's logo, for the top of every page. The body is the PNG or JPEG file itself. */
    @PutMapping(value = "/logo", consumes = {MediaType.IMAGE_PNG_VALUE, MediaType.IMAGE_JPEG_VALUE,
            MediaType.IMAGE_GIF_VALUE, MediaType.APPLICATION_OCTET_STREAM_VALUE})
    @PreAuthorize("hasAuthority('entities.manage')")
    @Transactional
    public Branding uploadLogo(InputStream body) throws IOException {
        var logo = LogoImages.normalise(LogoImages.readUpload(body));
        jdbc.sql("""
                INSERT INTO tenant_branding (tenant_id, logo, logo_type, logo_width, logo_height, updated_at)
                VALUES (:tenant, :logo, :type, :w, :h, now())
                ON CONFLICT (tenant_id) DO UPDATE SET logo = EXCLUDED.logo, logo_type = EXCLUDED.logo_type,
                    logo_width = EXCLUDED.logo_width, logo_height = EXCLUDED.logo_height, updated_at = now()
                """).param("tenant", TenantContext.require()).param("logo", logo.image())
                .param("type", logo.contentType()).param("w", logo.width()).param("h", logo.height()).update();
        audit.record(AuthenticatedUser.userId(), "BRANDING_LOGO_CHANGED", "tenant", TenantContext.require(),
                Map.of("width", logo.width(), "height", logo.height()));
        return branding();
    }

    @DeleteMapping("/logo")
    @PreAuthorize("hasAuthority('entities.manage')")
    @Transactional
    public Branding deleteLogo() {
        jdbc.sql("UPDATE tenant_branding SET logo = NULL, logo_type = NULL, logo_width = NULL, logo_height = NULL")
                .update();
        audit.record(AuthenticatedUser.userId(), "BRANDING_LOGO_REMOVED", "tenant", TenantContext.require(), Map.of());
        return branding();
    }

    // ------------------------------------------------------------------------------------
    // Before sign-in
    // ------------------------------------------------------------------------------------

    public record PublicBranding(String slug, String name, String appName, String primaryColor, boolean hasLogo,
            OffsetDateTime logoUpdatedAt, boolean hidePoweredBy) {
    }

    /** The sign-in page's look for a workspace address (?workspace=) or a workspace's own domain. */
    @GetMapping("/public")
    public PublicBranding publicBranding(@RequestParam(required = false) String slug,
            @RequestParam(required = false) String host) {
        if ((slug == null || slug.isBlank()) && (host == null || host.isBlank())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Give a workspace address or a host");
        }
        PublicBranding b = jdbc.sql("SELECT * FROM public_branding(:slug, :host)")
                .param("slug", slug == null || slug.isBlank() ? null : slug.trim())
                .param("host", host == null || host.isBlank() ? null : host.trim())
                .query(PublicBranding.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "No such workspace"));
        if (licences.onPremise()) {
            // On-premise, the licence decides white-labelling, not the workspace's hosted plan.
            var licence = licences.status().licence();
            boolean hide = b.hidePoweredBy() || hiddenWanted(b.slug());
            b = new PublicBranding(b.slug(), b.name(), b.appName(), b.primaryColor(), b.hasLogo(), b.logoUpdatedAt(),
                    hide && licence != null && licence.whiteLabel());
        }
        return b;
    }

    /** Whether the workspace asked to hide "Powered by", whatever its hosted plan says. */
    private boolean hiddenWanted(String slug) {
        return jdbc.sql("SELECT hide_powered_by FROM public_branding_hide_wanted(:slug)").param("slug", slug)
                .query(Boolean.class).optional().orElse(false);
    }

    record LogoRow(byte[] logo, String logoType) {
    }

    @GetMapping("/public/logo")
    public ResponseEntity<byte[]> publicLogo(@RequestParam String slug) {
        LogoRow logo = jdbc.sql("SELECT * FROM public_branding_logo(:slug)").param("slug", slug.trim())
                .query(LogoRow.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "This workspace has no logo"));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(logo.logoType()))
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic()).body(logo.logo());
    }
}
