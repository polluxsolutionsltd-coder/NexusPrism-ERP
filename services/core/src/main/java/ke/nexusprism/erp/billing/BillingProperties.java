package ke.nexusprism.erp.billing;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How workspaces are billed.
 *
 * @param graceDays           days after a paid period ends before the workspace turns read-only
 * @param dueDays             days a subscription invoice gives to pay
 * @param trialPlan           the plan whose limits a trial has
 * @param paymentInstructions how to pay, shown on every open invoice (bank account, M-Pesa paybill)
 */
@ConfigurationProperties("nexusprism.billing")
public record BillingProperties(Integer graceDays, Integer dueDays, String trialPlan, String paymentInstructions) {

    public BillingProperties {
        graceDays = graceDays == null ? 7 : graceDays;
        dueDays = dueDays == null ? 7 : dueDays;
        trialPlan = trialPlan == null || trialPlan.isBlank() ? "BUSINESS" : trialPlan;
        paymentInstructions = paymentInstructions == null || paymentInstructions.isBlank()
                ? "Pay by bank transfer or M-Pesa and quote the invoice number as the reference. "
                        + "Your workspace is extended as soon as the payment is confirmed."
                : paymentInstructions;
    }
}
