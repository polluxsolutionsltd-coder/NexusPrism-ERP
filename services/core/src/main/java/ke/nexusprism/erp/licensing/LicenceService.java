package ke.nexusprism.erp.licensing;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * The licence of an on-premise installation: where it comes from, whether it is genuine, and what it
 * allows today. On Pollux's own hosted service it also issues licences, when the signing key is set.
 */
@Service
public class LicenceService {

    private static final Logger log = LoggerFactory.getLogger(LicenceService.class);
    private static final Duration CACHE = Duration.ofSeconds(60);
    /** Days before expiry when everyone starts seeing a reminder. */
    public static final int REMIND_DAYS = 30;
    private static final String NO_PUBLIC_KEY = "This version of NexusPrism cannot check licence keys yet: "
            + "Pollux has not built its licence public key into it. Ask Pollux for an updated version.";

    private final JdbcClient jdbc;
    private final LicensingProperties properties;
    private final ObjectMapper json;
    private final PublicKey publicKey;
    private final PrivateKey signingKey;
    private final Clock clock;
    private volatile Loaded loaded;

    @Autowired
    public LicenceService(JdbcClient jdbc, LicensingProperties properties, ObjectMapper json) {
        this(jdbc, properties, json, Clock.systemUTC());
    }

    LicenceService(JdbcClient jdbc, LicensingProperties properties, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.json = json;
        this.clock = clock;
        String publicKeyText = readResource("licensing/licence-public-key.txt").strip();
        // Until Pollux's own public key is put in the build, no licence can be accepted.
        this.publicKey = publicKeyText.startsWith("NOT-SET-UP") ? null : LicenceCodec.publicKey(publicKeyText);
        this.signingKey = properties.signingKey() == null || properties.signingKey().isBlank()
                ? null : LicenceCodec.privateKey(properties.signingKey());
        if (signingKey != null) {
            if (publicKey == null) {
                throw new IllegalStateException("NEXUSPRISM_LICENCE_SIGNING_KEY is set, but this version has no licence "
                        + "public key built in yet (see tools/licence/README.md).");
            }
            checkSigningKeyMatches();
        }
    }

    private static String readResource(String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new IllegalStateException("Missing " + path, e);
        }
    }

    /** Refuses to start with a signing key whose licences this build would reject. */
    private void checkSigningKeyMatches() {
        Licence probe = new Licence("probe", "probe", "probe", null, null, 1, false, LocalDate.now(clock),
                LocalDate.now(clock), 0, null);
        try {
            LicenceCodec.verify(LicenceCodec.sign(probe, signingKey, json), publicKey, json);
        } catch (LicenceCodec.InvalidLicenceException e) {
            throw new IllegalStateException("NEXUSPRISM_LICENCE_SIGNING_KEY does not match the licence public key "
                    + "built into this version, so licences it issued would be refused.");
        }
    }

    public boolean onPremise() {
        return properties.onPremise();
    }

    // ------------------------------------------------------------------------------------
    // The installed licence
    // ------------------------------------------------------------------------------------

    /**
     * Where the installation stands today.
     *
     * @param state    NOT_REQUIRED (hosted service), LICENSED, EXPIRING (within 30 days of the end), GRACE
     *                 (past the end, within the grace days), EXPIRED (read-only), MISSING or INVALID (read-only)
     * @param daysLeft days to the last valid day, negative once past it
     * @param source   where the licence came from: database, environment or file
     * @param problem  why a licence key was refused, for INVALID
     */
    public record Status(String mode, String state, boolean readOnly, Licence licence, Integer daysLeft,
            String source, String problem) {
    }

    private record Loaded(String text, String source, Licence licence, String problem, Instant at) {
    }

    public Status status() {
        if (!onPremise()) {
            return new Status(properties.mode(), "NOT_REQUIRED", false, null, null, null, null);
        }
        Loaded l = load();
        if (l.licence() == null) {
            return new Status(properties.mode(), l.text() == null ? "MISSING" : "INVALID", true, null, null, l.source(),
                    l.problem());
        }
        Licence lic = l.licence();
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        int daysLeft = (int) ChronoUnit.DAYS.between(today, lic.expiresOn());
        String state;
        if (daysLeft < -lic.graceDays()) {
            state = "EXPIRED";
        } else if (daysLeft < 0) {
            state = "GRACE";
        } else if (daysLeft <= REMIND_DAYS) {
            state = "EXPIRING";
        } else {
            state = "LICENSED";
        }
        return new Status(properties.mode(), state, state.equals("EXPIRED"), lic, daysLeft, l.source(), null);
    }

    private Loaded load() {
        Loaded l = loaded;
        if (l != null && l.at().plus(CACHE).isAfter(clock.instant())) {
            return l;
        }
        String text = jdbc.sql("SELECT licence FROM installation_licence WHERE id = 1").query(String.class)
                .optional().orElse(null);
        String source = "database";
        if (text == null && properties.licence() != null && !properties.licence().isBlank()) {
            text = properties.licence();
            source = "environment";
        }
        if (text == null && properties.licenceFile() != null && !properties.licenceFile().isBlank()) {
            try {
                text = Files.readString(Path.of(properties.licenceFile())).strip();
                source = "file";
            } catch (IOException e) {
                log.warn("Cannot read the licence file {}: {}", properties.licenceFile(), e.getMessage());
            }
        }
        if (text == null) {
            l = new Loaded(null, null, null, null, clock.instant());
        } else if (publicKey == null) {
            l = new Loaded(text, source, null, NO_PUBLIC_KEY, clock.instant());
        } else {
            try {
                l = new Loaded(text, source, LicenceCodec.verify(text, publicKey, json), null, clock.instant());
            } catch (LicenceCodec.InvalidLicenceException e) {
                log.warn("The licence from the {} was refused: {}", source, e.getMessage());
                l = new Loaded(text, source, null, e.getMessage(), clock.instant());
            }
        }
        loaded = l;
        return l;
    }

    /** Checks a licence key and installs it, replacing the one before. */
    public Status install(String text) {
        Licence licence = read(text);
        String compact = text.replaceAll("\\s+", "");
        jdbc.sql("""
                INSERT INTO installation_licence (id, licence, installed_at) VALUES (1, :licence, now())
                ON CONFLICT (id) DO UPDATE SET licence = EXCLUDED.licence, installed_at = now()
                """).param("licence", compact).update();
        log.info("Installed licence {} for {}, valid to {}", licence.id(), licence.customer(), licence.expiresOn());
        loaded = null;
        return status();
    }

    // ------------------------------------------------------------------------------------
    // Issuing (Pollux's own service)
    // ------------------------------------------------------------------------------------

    public boolean canIssue() {
        return signingKey != null;
    }

    public record IssuedLicence(UUID id, String customer, String plan, Integer maxUsers, Integer maxCompanies,
            int maxWorkspaces, boolean whiteLabel, LocalDate issuedOn, LocalDate expiresOn, int graceDays,
            LocalDate supportUntil, String notes, String licence) {
    }

    public IssuedLicence issue(Licence request, String notes) {
        if (signingKey == null) {
            throw new IllegalStateException("No signing key");
        }
        UUID id = UUID.randomUUID();
        Licence licence = new Licence(id.toString(), request.customer().strip(), request.plan().strip(),
                request.maxUsers(), request.maxCompanies(), request.maxWorkspaces(), request.whiteLabel(),
                LocalDate.now(clock.withZone(ZoneOffset.UTC)), request.expiresOn(), request.graceDays(),
                request.supportUntil());
        String key = LicenceCodec.sign(licence, signingKey, json);
        jdbc.sql("""
                INSERT INTO issued_licences (id, customer, plan, max_users, max_companies, max_workspaces, white_label,
                    issued_on, expires_on, grace_days, support_until, notes, licence)
                VALUES (:id, :customer, :plan, :users, :companies, :workspaces, :wl, :issued, :expires, :grace,
                    :support, :notes, :licence)
                """).param("id", id).param("customer", licence.customer()).param("plan", licence.plan())
                .param("users", licence.maxUsers()).param("companies", licence.maxCompanies())
                .param("workspaces", licence.maxWorkspaces()).param("wl", licence.whiteLabel())
                .param("issued", licence.issuedOn()).param("expires", licence.expiresOn())
                .param("grace", licence.graceDays()).param("support", licence.supportUntil())
                .param("notes", notes == null ? "" : notes.strip()).param("licence", key).update();
        return issued().stream().filter(i -> i.id().equals(id)).findFirst().orElseThrow();
    }

    public List<IssuedLicence> issued() {
        return jdbc.sql("SELECT * FROM issued_licences ORDER BY created_at DESC").query(IssuedLicence.class).list();
    }

    /** Reads a licence key without installing it, to show what it grants. */
    public Licence read(String text) {
        if (publicKey == null) {
            throw new LicenceCodec.InvalidLicenceException(NO_PUBLIC_KEY);
        }
        return LicenceCodec.verify(text, publicKey, json);
    }
}
