package ke.nexusprism.erp.countries;

import java.math.BigDecimal;
import java.util.List;
import ke.nexusprism.erp.documents.TaxCode;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;

/**
 * What changes from one country to the next for a company: the sales tax and its rates, what
 * the tax number and tax authority are called, which e-invoicing system applies, and whether
 * the ERP can run payroll there yet.
 *
 * <p>Document lines carry a tax <em>category</em>, using the letters KRA eTIMS uses: A exempt,
 * B standard rate, C zero-rated, D outside the tax, E reduced rate. The category is the same
 * everywhere, so an item set up once is taxed correctly by every company in the group; the
 * company's country pack says what the rate is.
 */
public record CountryPack(
        String code,
        String name,
        String defaultCurrency,
        String taxName,
        String taxIdLabel,
        String taxAuthority,
        List<TaxCategory> taxCodes,
        String eInvoicing,
        boolean eInvoicingIntegrated,
        boolean payroll,
        String notes) {

    /** One tax category as it applies in this country; {@code available} false when there is no such rate. */
    public record TaxCategory(String code, String label, BigDecimal rate, boolean available) {
    }

    public TaxCategory category(TaxCode code) {
        return taxCodes.stream().filter(c -> c.code().equals(code.name())).findFirst().orElseThrow();
    }

    /** The rate for a category, or 422 when the country has no such rate. */
    public BigDecimal rate(TaxCode code, int lineNo) {
        TaxCategory c = category(code);
        if (!c.available()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Line " + lineNo + ": " + name + " has no "
                    + c.label().toLowerCase() + " " + taxName + " rate; choose another tax code");
        }
        return c.rate();
    }

    /** Short label for a document line, such as "16%", "Exempt" or "Zero-rated". */
    public String shortLabel(TaxCode code) {
        return switch (code) {
            case A -> "Exempt";
            case C -> "0%";
            case D -> "Non-" + taxName;
            case B, E -> category(code).rate().movePointRight(2).stripTrailingZeros().toPlainString() + "%";
        };
    }
}
