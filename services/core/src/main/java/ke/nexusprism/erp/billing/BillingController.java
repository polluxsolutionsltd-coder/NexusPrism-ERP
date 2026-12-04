package ke.nexusprism.erp.billing;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** A workspace's own plan, usage and subscription invoices. */
@RestController
@RequestMapping("/api/v1/billing")
public class BillingController {

    private final SubscriptionService subscriptions;
    private final BillingService billing;
    private final BillingProperties properties;

    public BillingController(SubscriptionService subscriptions, BillingService billing, BillingProperties properties) {
        this.subscriptions = subscriptions;
        this.billing = billing;
        this.properties = properties;
    }

    /** Where the workspace stands, for everyone signed in: the banner shows it when it needs attention. */
    @GetMapping("/status")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public SubscriptionService.Subscription status() {
        return subscriptions.current();
    }

    public record Billing(SubscriptionService.Subscription subscription, SubscriptionService.Usage usage,
            List<SubscriptionService.Plan> plans, List<BillingService.Invoice> invoices, String paymentInstructions) {
    }

    @GetMapping
    @PreAuthorize("hasAuthority('billing.manage')")
    @Transactional(readOnly = true)
    public Billing billing() {
        return new Billing(subscriptions.current(), subscriptions.usage(), subscriptions.plans(true),
                billing.invoices(), properties.paymentInstructions());
    }

    public record ChoosePlan(@NotBlank String planCode, @NotBlank @Pattern(regexp = "MONTHLY|ANNUAL") String billingCycle) {
    }

    /** Chooses a plan and cycle: issues the invoice to pay. */
    @PostMapping("/invoices")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('billing.manage')")
    @Transactional
    public BillingService.Invoice choose(@Valid @RequestBody ChoosePlan request) {
        if (subscriptions.current().billingCycle().equals("LICENCE")) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "This installation runs on a licence from Pollux, not a monthly plan. Ask Pollux to renew or extend it.");
        }
        return billing.request(request.planCode(), request.billingCycle(), AuthenticatedUser.userId());
    }

    @PostMapping("/invoices/{id}/cancel")
    @PreAuthorize("hasAuthority('billing.manage')")
    @Transactional
    public BillingService.Invoice cancel(@PathVariable UUID id) {
        return billing.cancel(id, AuthenticatedUser.userId());
    }
}
