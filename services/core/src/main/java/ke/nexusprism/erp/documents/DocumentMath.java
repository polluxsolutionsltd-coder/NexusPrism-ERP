package ke.nexusprism.erp.documents;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;

/**
 * Line and total arithmetic shared by quotations, invoices, purchase orders and bills.
 * Net and VAT are rounded to cents per line, and totals are sums of the rounded lines,
 * which is how the amounts appear on the printed document and on eTIMS.
 */
public final class DocumentMath {

    private DocumentMath() {
    }

    /**
     * A line as entered. {@code accountId} is the income or expense account, if chosen. A sales
     * line can carry the period a service is delivered over; its income is then recognised over
     * that period rather than when invoiced.
     */
    public record LineInput(String itemCode, String description, BigDecimal quantity, BigDecimal unitPrice,
            BigDecimal discountPercent, String taxCode, UUID businessLineId, UUID accountId,
            java.time.LocalDate serviceFrom, java.time.LocalDate serviceTo) {

        public LineInput(String itemCode, String description, BigDecimal quantity, BigDecimal unitPrice,
                BigDecimal discountPercent, String taxCode, UUID businessLineId, UUID accountId) {
            this(itemCode, description, quantity, unitPrice, discountPercent, taxCode, businessLineId, accountId,
                    null, null);
        }
    }

    public record Line(int lineNo, String itemCode, String description, BigDecimal quantity, BigDecimal unitPrice,
            BigDecimal discountPercent, TaxCode taxCode, UUID businessLineId, UUID accountId, BigDecimal netAmount,
            BigDecimal taxAmount, java.time.LocalDate serviceFrom, java.time.LocalDate serviceTo) {

        public Line(int lineNo, String itemCode, String description, BigDecimal quantity, BigDecimal unitPrice,
                BigDecimal discountPercent, TaxCode taxCode, UUID businessLineId, UUID accountId,
                BigDecimal netAmount, BigDecimal taxAmount) {
            this(lineNo, itemCode, description, quantity, unitPrice, discountPercent, taxCode, businessLineId,
                    accountId, netAmount, taxAmount, null, null);
        }

        public BigDecimal grossAmount() {
            return netAmount.add(taxAmount);
        }
    }

    public record Totals(List<Line> lines, BigDecimal subtotal, BigDecimal taxTotal, BigDecimal total) {
    }

    /**
     * Gives lines without a business line the document's own, so the journal and the reports
     * by business line follow the document. A line's own business line is kept.
     */
    public static List<LineInput> withBusinessLine(List<LineInput> inputs, UUID businessLineId) {
        if (inputs == null || businessLineId == null) {
            return inputs;
        }
        return inputs.stream()
                .map(l -> l == null || l.businessLineId() != null ? l
                        : new LineInput(l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                                l.discountPercent(), l.taxCode(), businessLineId, l.accountId(), l.serviceFrom(),
                                l.serviceTo()))
                .toList();
    }

    public static Totals calculate(ke.nexusprism.erp.countries.CountryPack country, List<LineInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            throw unprocessable("A document needs at least one line");
        }
        if (inputs.size() > 500) {
            throw unprocessable("A document can have at most 500 lines");
        }
        List<Line> lines = new ArrayList<>();
        BigDecimal subtotal = Money.ZERO;
        BigDecimal taxTotal = Money.ZERO;
        int lineNo = 1;
        for (LineInput in : inputs) {
            if (in.description() == null || in.description().isBlank()) {
                throw unprocessable("Line " + lineNo + " needs a description");
            }
            if (in.quantity() == null || in.quantity().signum() <= 0) {
                throw unprocessable("Line " + lineNo + " needs a quantity above zero");
            }
            if (in.unitPrice() == null || in.unitPrice().signum() < 0) {
                throw unprocessable("Line " + lineNo + " needs a unit price of zero or more");
            }
            BigDecimal discount = in.discountPercent() == null ? BigDecimal.ZERO : in.discountPercent();
            if (discount.signum() < 0 || discount.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw unprocessable("Line " + lineNo + " has a discount outside 0 to 100%");
            }
            if ((in.serviceFrom() == null) != (in.serviceTo() == null)) {
                throw unprocessable("Line " + lineNo + " needs both the start and the end of its service period");
            }
            if (in.serviceFrom() != null && (in.serviceTo().isBefore(in.serviceFrom())
                    || in.serviceTo().isAfter(in.serviceFrom().plusYears(10)))) {
                throw unprocessable("Line " + lineNo + ": the service period must end after it starts, within 10 years");
            }
            TaxCode tax = TaxCode.parse(in.taxCode());
            BigDecimal quantity = in.quantity().setScale(3, RoundingMode.HALF_UP);
            BigDecimal price = in.unitPrice().setScale(4, RoundingMode.HALF_UP);
            BigDecimal gross = quantity.multiply(price);
            BigDecimal net = Money.of(gross.subtract(gross.multiply(discount).movePointLeft(2)));
            BigDecimal vat = Money.of(net.multiply(country.rate(tax, lineNo)));
            lines.add(new Line(lineNo++, blankToNull(in.itemCode()), in.description().trim(), quantity, price,
                    discount.setScale(2, RoundingMode.HALF_UP), tax, in.businessLineId(), in.accountId(), net, vat,
                    in.serviceFrom(), in.serviceTo()));
            subtotal = subtotal.add(net);
            taxTotal = taxTotal.add(vat);
        }
        return new Totals(lines, subtotal, taxTotal, subtotal.add(taxTotal));
    }

    /** Converts a document-currency amount to base currency at the document's rate. */
    public static BigDecimal toBase(BigDecimal amount, BigDecimal exchangeRate) {
        return Money.of(amount.multiply(exchangeRate));
    }

    /**
     * The base-currency amount of a receivable or payable that settling {@code amount} more of
     * a document clears, given {@code before} already settled. Computed as a difference of
     * rounded running totals, so the pieces always add up exactly to the original balance.
     */
    public static BigDecimal settlementInBase(BigDecimal before, BigDecimal amount, BigDecimal rate) {
        return toBase(before.add(amount), rate).subtract(toBase(before, rate));
    }

    /**
     * The exchange rate to use: 1 for the company's base currency, otherwise the rate given,
     * which must be positive.
     */
    public static BigDecimal exchangeRate(String currency, String baseCurrency, BigDecimal given) {
        if (currency.equalsIgnoreCase(baseCurrency)) {
            if (given != null && given.compareTo(BigDecimal.ONE) != 0) {
                throw unprocessable("The exchange rate for the base currency " + baseCurrency + " must be 1");
            }
            return BigDecimal.ONE;
        }
        if (given == null || given.signum() <= 0) {
            throw unprocessable("An exchange rate to " + baseCurrency + " is needed for " + currency);
        }
        return given.setScale(6, RoundingMode.HALF_UP);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
