package ke.nexusprism.erp.demo;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.entities.LogoImages;
import ke.nexusprism.erp.identity.RoleRepository;
import ke.nexusprism.erp.identity.UserRepository;
import ke.nexusprism.erp.platform.PlatformController;
import ke.nexusprism.erp.platform.TenantProvisioningService;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates the "pollux-group" demo organisation (Pollux and Millenium, one admin, two
 * read-only users) the first time a demo deployment starts. Does nothing if it exists.
 */
@Component
public class DemoDataSeeder {

    public static final String SLUG = "pollux-group";

    private static final Map<String, String> LOGOS = Map.of(
            "POLLUX", "branding/pollux.jpg",
            "MILLENIUM", "branding/millenium.jpg");

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    private final DemoProperties demo;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final TenantProvisioningService provisioning;
    private final LegalEntityRepository entities;
    private final RoleRepository roles;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;

    public DemoDataSeeder(DemoProperties demo, JdbcClient jdbc, TransactionTemplate tx,
            TenantProvisioningService provisioning, LegalEntityRepository entities, RoleRepository roles,
            UserRepository users, PasswordEncoder passwordEncoder) {
        this.demo = demo;
        this.jdbc = jdbc;
        this.tx = tx;
        this.provisioning = provisioning;
        this.entities = entities;
        this.roles = roles;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seed() {
        if (!demo.enabled()) {
            return;
        }
        if (isBlank(demo.adminPassword()) || demo.adminPassword().length() < 12
                || isBlank(demo.viewerPassword()) || demo.viewerPassword().length() < 12) {
            log.warn("Demo data is enabled but the demo passwords are missing or shorter than 12 characters; skipping");
            return;
        }
        UUID existing = jdbc.sql("SELECT resolve_tenant_id(:slug)").param("slug", SLUG).query(UUID.class).optional().orElse(null);
        if (existing != null) {
            log.info("Demo organisation '{}' already exists", SLUG);
            attachLogos(existing);
            return;
        }

        var created = provisioning.provision(new PlatformController.ProvisionTenant(
                SLUG, "Pollux Group", "KES", "KE", 1,
                new PlatformController.FirstLegalEntity("POLLUX", "Pollux Solutions Ltd", null),
                new PlatformController.FirstAdmin("admin@pollux.demo", "Group Administrator", demo.adminPassword())));

        TenantContext.callAs(created.tenantId(), () -> tx.execute(status -> {
            entities.insert("MILLENIUM", "Millenium Instrumentation", null, "KES", "KE");
            List<UUID> viewer = roles.findIdsByCodes(List.of(RoleRepository.VIEWER));
            String hash = passwordEncoder.encode(demo.viewerPassword());
            users.assignRoles(users.insert("finance@pollux.demo", "Finance Officer", hash), viewer);
            users.assignRoles(users.insert("engineer@millenium.demo", "Project Engineer", hash), viewer);
            return null;
        }));
        log.info("Created demo organisation '{}'", SLUG);
        attachLogos(created.tenantId());
    }

    /** Gives Pollux and Millenium their logos, unless someone has already set one. */
    void attachLogos(UUID tenantId) {
        TenantContext.callAs(tenantId, () -> tx.execute(status -> {
            for (var entity : entities.findAll()) {
                String resource = LOGOS.get(entity.code());
                if (resource == null || entity.hasLogo()) {
                    continue;
                }
                try (var in = new ClassPathResource(resource).getInputStream()) {
                    entities.saveLogo(entity.id(), LogoImages.normalise(in.readAllBytes()));
                    log.info("Added the {} logo", entity.code());
                } catch (IOException e) {
                    log.warn("Could not read {}: {}", resource, e.getMessage());
                }
            }
            return null;
        }));
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
