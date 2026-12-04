package ke.nexusprism.erp.billing;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Makes a workspace read-only when its trial has ended or its payment is overdue past the grace days:
 * people can still sign in, look at and export everything, and pay, but changes are refused with 402.
 */
public class SubscriptionGuardFilter extends OncePerRequestFilter {

    private static final String PAY = " You can still see everything, but changes need a paid plan."
            + " An administrator can choose one under Billing.";
    private static final String LICENCE = " You can still see everything, but changes need a licence."
            + " Your IT team can install a new licence key from Pollux in the operator console.";

    private final SubscriptionService subscriptions;

    public SubscriptionGuardFilter(SubscriptionService subscriptions) {
        this.subscriptions = subscriptions;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String method = request.getMethod();
        String path = request.getRequestURI();
        return method.equals("GET") || method.equals("HEAD") || method.equals("OPTIONS")
                || !path.startsWith("/api/")
                || path.startsWith("/api/v1/billing")
                || path.startsWith("/api/v1/auth/")
                || path.startsWith("/api/v1/platform/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (TenantContext.current().isPresent()) {
            var sub = subscriptions.current();
            if (sub.readOnly()) {
                String detail = switch (sub.state()) {
                    case "TRIAL_ENDED" -> "Your free trial has ended." + PAY;
                    case "CANCELLED" -> "This workspace's subscription is cancelled." + PAY;
                    case "LICENCE_EXPIRED" -> "This installation's licence has expired." + LICENCE;
                    case "UNLICENSED" -> "This installation has no valid licence." + LICENCE;
                    default -> "Payment for this workspace is overdue." + PAY;
                };
                response.setStatus(HttpServletResponse.SC_PAYMENT_REQUIRED);
                response.setContentType("application/problem+json");
                response.getWriter().write("{\"status\":402,\"title\":\"Payment Required\",\"detail\":\"" + detail + "\"}");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
