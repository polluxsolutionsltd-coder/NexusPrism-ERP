package ke.nexusprism.erp.documents;

import java.math.BigDecimal;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;

/** Kenyan VAT treatment of a document line, using the KRA eTIMS tax type letters. */
public enum TaxCode {
    A("Exempt", "0"),
    B("VAT 16%", "0.16"),
    C("Zero-rated", "0"),
    D("Non-VAT", "0"),
    E("VAT 8%", "0.08");

    private final String label;
    private final BigDecimal rate;

    TaxCode(String label, String rate) {
        this.label = label;
        this.rate = new BigDecimal(rate);
    }

    public String label() {
        return label;
    }

    public BigDecimal rate() {
        return rate;
    }

    /** The eTIMS rate as a whole percentage (16, 8 or 0). */
    public BigDecimal percent() {
        return rate.movePointRight(2).stripTrailingZeros();
    }

    public static TaxCode parse(String code) {
        try {
            return TaxCode.valueOf(code == null ? "B" : code.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Unknown tax code " + code + "; use A, B, C, D or E");
        }
    }
}
