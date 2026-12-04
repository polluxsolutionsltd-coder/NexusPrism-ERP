package ke.nexusprism.erp.documents.pdf;

import java.util.List;

/**
 * Everything printed on one business document, already formatted as text. Builders in
 * {@link DocumentPdfController} fill it from quotations, invoices, orders, bills, receipts
 * and payments; {@link DocumentPdfRenderer} lays it out the same way for all of them.
 */
public record PrintableDocument(
        Company company,
        String title,
        String number,
        /** Large diagonal text across each page, such as DRAFT or CANCELLED; null for none. */
        String watermark,
        String partyHeading,
        Party party,
        /** Label and value pairs shown beside the party: dates, references, terms. */
        List<Field> fields,
        /** The document lines; null for documents without lines (receipts, payments). */
        List<Line> lines,
        /** An extra table, such as the invoices a receipt was applied to; null for none. */
        Table table,
        String currency,
        /** Totals at the foot of the document; the last one is emphasised. */
        List<Field> totals,
        String notes,
        /** Text printed under "Payment details", such as the company's bank account. */
        String paymentDetails,
        Etims etims,
        /** Signature boxes at the end, such as "Prepared by" and "Approved by"; empty for none. */
        List<String> signatures,
        /** Further tables after the first, such as a commission projection; empty for none. */
        List<Table> moreTables,
        /** A signature captured on screen, such as a customer accepting a handover; null for none. */
        Signed signed) {

    public PrintableDocument(Company company, String title, String number, String watermark, String partyHeading,
            Party party, List<Field> fields, List<Line> lines, Table table, String currency, List<Field> totals,
            String notes, String paymentDetails, Etims etims, List<String> signatures, List<Table> moreTables) {
        this(company, title, number, watermark, partyHeading, party, fields, lines, table, currency, totals, notes,
                paymentDetails, etims, signatures, moreTables, null);
    }

    public PrintableDocument(Company company, String title, String number, String watermark, String partyHeading,
            Party party, List<Field> fields, List<Line> lines, Table table, String currency, List<Field> totals,
            String notes, String paymentDetails, Etims etims, List<String> signatures) {
        this(company, title, number, watermark, partyHeading, party, fields, lines, table, currency, totals, notes,
                paymentDetails, etims, signatures, List.of(), null);
    }

    /** The issuing company; {@code taxIdLabel} and {@code taxName} come from its country, such as "KRA PIN" and "VAT". */
    public record Company(String name, String taxPin, String address, String phone, String email, String website,
            byte[] logo, String taxIdLabel, String taxName) {
    }

    public record Party(String name, String taxPin, String address, String email, String phone) {
    }

    public record Field(String label, String value) {
    }

    public record Line(String number, String itemCode, String description, String quantity, String unitPrice,
            String discount, String tax, String amount) {
    }

    public record Table(String heading, List<String> columns, List<List<String>> rows) {
    }

    /** A signature image (PNG) with who signed and when. */
    public record Signed(String heading, byte[] image, String name, String detail) {
    }

    /** KRA eTIMS signature details for a tax invoice or credit note. */
    public record Etims(String heading, List<Field> fields, String verificationUrl, String note) {
    }
}
