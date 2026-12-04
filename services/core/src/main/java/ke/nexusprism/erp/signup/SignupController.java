package ke.nexusprism.erp.signup;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import ke.nexusprism.erp.countries.CountryPack;
import ke.nexusprism.erp.countries.CountryPacks;
import ke.nexusprism.erp.platform.PlatformController;
import ke.nexusprism.erp.platform.TenantProvisioningService;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Lets a firm create its own workspace: a tenant with its first company and an administrator,
 * on a trial. Open to anyone when sign-up is switched on, so it is rate limited per address
 * and carries a hidden field that people leave empty and form-filling robots do not.
 */
@RestController
@RequestMapping("/api/v1/signup")
public class SignupController {

    /** Addresses kept for the platform's own pages and ones easily mistaken for them. */
    private static final Set<String> RESERVED = Set.of("admin", "api", "app", "www", "platform", "support", "help",
            "login", "signup", "status", "billing", "mail", "docs", "field", "demo", "nexusprism");

    private final SignupProperties properties;
    private final TenantProvisioningService provisioning;
    private final JdbcClient jdbc;
    private final Map<String, Deque<Instant>> attempts = new ConcurrentHashMap<>();

    private final boolean open;

    public SignupController(SignupProperties properties, TenantProvisioningService provisioning, JdbcClient jdbc,
            ke.nexusprism.erp.licensing.LicensingProperties deployment) {
        this.properties = properties;
        // An on-premise installation belongs to one customer: nobody signs up to it.
        this.open = properties.enabled() && !deployment.onPremise();
        this.provisioning = provisioning;
        this.jdbc = jdbc;
    }

    public record Status(boolean enabled, int trialDays, List<CountryPack> countries) {
    }

    @GetMapping
    public Status status() {
        return new Status(open, properties.trialDays(), CountryPacks.all());
    }

    public record Availability(String slug, boolean available, String reason) {
    }

    /** Whether a workspace address can be used. */
    @GetMapping("/check")
    public Availability check(@RequestParam String slug) {
        requireEnabled();
        String s = slug.trim().toLowerCase(Locale.ROOT);
        String problem = slugProblem(s);
        return new Availability(s, problem == null, problem);
    }

    private String slugProblem(String s) {
        if (!s.matches("[a-z0-9][a-z0-9-]{2,40}") || s.endsWith("-")) {
            return "Use 3 to 41 lower-case letters, digits and dashes, starting with a letter or digit";
        }
        if (RESERVED.contains(s)) {
            return "That address is reserved";
        }
        Boolean taken = jdbc.sql("SELECT tenant_slug_taken(:s)").param("s", s).query(Boolean.class).single();
        return Boolean.TRUE.equals(taken) ? "That address is taken" : null;
    }

    public record SignupRequest(
            @NotBlank @Size(max = 120) String companyName,
            @NotBlank String slug,
            @NotBlank @Pattern(regexp = "[A-Za-z]{2}") String countryCode,
            @Pattern(regexp = "[A-Za-z]{3}") String baseCurrency,
            String taxPin,
            @NotBlank @Size(max = 120) String fullName,
            @NotBlank @Email String email,
            @NotBlank @Size(min = 12, max = 128) String password,
            @AssertTrue(message = "Accept the terms of service to continue") boolean acceptTerms,
            String website) {
    }

    public record SignupResult(String slug, String companyName, String email, int trialDays) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SignupResult signup(@Valid @RequestBody SignupRequest r, HttpServletRequest http) {
        requireEnabled();
        limit(clientAddress(http));
        if (r.website() != null && !r.website().isBlank()) {
            // The hidden field was filled in: a robot. Answer as if nothing were wrong.
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Sign-up could not be completed");
        }
        String slug = r.slug().trim().toLowerCase(Locale.ROOT);
        String problem = slugProblem(slug);
        if (problem != null) {
            throw new ApiException(HttpStatus.CONFLICT, problem);
        }
        String country = r.countryCode().toUpperCase(Locale.ROOT);
        CountryPack pack = CountryPacks.of(country);
        String currency = r.baseCurrency() != null && !r.baseCurrency().isBlank() ? r.baseCurrency().toUpperCase(Locale.ROOT)
                : pack.defaultCurrency();
        if (currency == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Choose the currency the books are kept in");
        }
        if (!passwordStrongEnough(r.password(), r.email())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Choose a password of at least 12 characters, mixing letters with digits or symbols, "
                            + "that is not your email address");
        }
        var request = new PlatformController.ProvisionTenant(slug, r.companyName().trim(), currency, country, 1,
                new PlatformController.FirstLegalEntity(entityCode(r.companyName()), r.companyName().trim(),
                        r.taxPin() == null || r.taxPin().isBlank() ? null : r.taxPin().trim().toUpperCase(Locale.ROOT)),
                new PlatformController.FirstAdmin(r.email().trim(), r.fullName().trim(), r.password()));
        provisioning.provision(request, properties.trialDays());
        return new SignupResult(slug, r.companyName().trim(), r.email().trim().toLowerCase(Locale.ROOT),
                properties.trialDays());
    }

    private void requireEnabled() {
        if (!open) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Sign-up is not open");
        }
    }

    static boolean passwordStrongEnough(String password, String email) {
        boolean letter = password.chars().anyMatch(Character::isLetter);
        boolean other = password.chars().anyMatch(c -> !Character.isLetter(c));
        return password.length() >= 12 && letter && other && !password.equalsIgnoreCase(email.trim());
    }

    /** A short company code from the name: "Acme Weighing Ltd" becomes "ACMEWE". */
    static String entityCode(String companyName) {
        String letters = companyName.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (letters.length() < 2) {
            return "MAIN";
        }
        return letters.substring(0, Math.min(6, letters.length()));
    }

    private static String clientAddress(HttpServletRequest http) {
        String forwarded = http.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return http.getRemoteAddr();
    }

    private void limit(String address) {
        Instant now = Instant.now();
        if (attempts.size() > 10_000) {
            attempts.clear();
        }
        Deque<Instant> times = attempts.computeIfAbsent(address, k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && times.peekFirst().isBefore(now.minusSeconds(3600))) {
                times.pollFirst();
            }
            if (times.size() >= properties.maxPerHourPerIp()) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                        "Too many sign-ups from this address; try again in an hour");
            }
            times.addLast(now);
        }
    }
}
