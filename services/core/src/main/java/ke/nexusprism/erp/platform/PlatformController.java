package ke.nexusprism.erp.platform;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Platform-operator endpoints. Guarded by the platform admin key (see PlatformAdminKeyFilter). */
@RestController
@RequestMapping("/api/v1/platform")
public class PlatformController {

    private final TenantProvisioningService provisioning;

    public PlatformController(TenantProvisioningService provisioning) {
        this.provisioning = provisioning;
    }

    @PostMapping("/tenants")
    @ResponseStatus(HttpStatus.CREATED)
    public TenantProvisioningService.ProvisionedTenant provision(@Valid @RequestBody ProvisionTenant request) {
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
