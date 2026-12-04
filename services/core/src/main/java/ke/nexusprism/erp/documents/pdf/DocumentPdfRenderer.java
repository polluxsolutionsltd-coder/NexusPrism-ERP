package ke.nexusprism.erp.documents.pdf;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import ke.nexusprism.erp.documents.pdf.PrintableDocument.Field;
import org.openpdf.text.Chunk;
import org.openpdf.text.Document;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.Image;
import org.openpdf.text.PageSize;
import org.openpdf.text.Paragraph;
import org.openpdf.text.Phrase;
import org.openpdf.text.Rectangle;
import org.openpdf.text.pdf.BaseFont;
import org.openpdf.text.pdf.PdfContentByte;
import org.openpdf.text.pdf.PdfGState;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfPageEventHelper;
import org.openpdf.text.pdf.PdfTemplate;
import org.openpdf.text.pdf.PdfWriter;
import org.springframework.stereotype.Component;

/**
 * Lays out a {@link PrintableDocument} on A4. It uses only the PDF standard fonts, so no
 * font files are loaded, and embeds the company's JPEG logo as it is stored, which keeps
 * memory use to a few hundred kilobytes per document.
 */
@Component
public class DocumentPdfRenderer {

    private static final Color INK = new Color(0x1F, 0x29, 0x37);
    private static final Color MUTED = new Color(0x5B, 0x66, 0x75);
    private static final Color RULE = new Color(0xD5, 0xDA, 0xE1);
    private static final Color SHADE = new Color(0xF1, 0xF3, 0xF6);
    private static final Color ACCENT = new Color(0x2F, 0x3A, 0x4A);

    private static final Font TITLE = new Font(Font.HELVETICA, 18, Font.BOLD, ACCENT);
    private static final Font COMPANY = new Font(Font.HELVETICA, 12, Font.BOLD, INK);
    private static final Font BODY = new Font(Font.HELVETICA, 9, Font.NORMAL, INK);
    private static final Font BOLD = new Font(Font.HELVETICA, 9, Font.BOLD, INK);
    private static final Font SMALL = new Font(Font.HELVETICA, 8, Font.NORMAL, MUTED);
    private static final Font LABEL = new Font(Font.HELVETICA, 7.5f, Font.BOLD, MUTED);
    private static final Font HEAD = new Font(Font.HELVETICA, 8, Font.BOLD, Color.WHITE);
    private static final Font TOTAL = new Font(Font.HELVETICA, 10.5f, Font.BOLD, INK);

    public byte[] render(PrintableDocument doc) {
        var out = new ByteArrayOutputStream(64 * 1024);
        Document pdf = new Document(PageSize.A4, 40, 40, 36, 54);
        try {
            PdfWriter writer = PdfWriter.getInstance(pdf, out);
            writer.setPageEvent(new Decorations(doc));
            pdf.addTitle(doc.title() + " " + doc.number());
            pdf.addAuthor(doc.company().name());
            pdf.addCreator("NexusPrism ERP");
            pdf.open();

            pdf.add(header(doc));
            pdf.add(rule(2, 12));
            pdf.add(partyAndFields(doc));
            if (doc.lines() != null) {
                pdf.add(lines(doc));
            }
            if (doc.table() != null) {
                pdf.add(table(doc.table()));
            }
            if (doc.moreTables() != null) {
                for (var more : doc.moreTables()) {
                    PdfPTable t = table(more);
                    t.setSpacingBefore(14);
                    pdf.add(t);
                }
            }
            if (doc.totals() != null && !doc.totals().isEmpty()) {
                pdf.add(totals(doc));
            }
            if (has(doc.notes())) {
                pdf.add(section("NOTES", doc.notes()));
            }
            if (has(doc.paymentDetails())) {
                pdf.add(section("PAYMENT DETAILS", doc.paymentDetails()));
            }
            if (doc.etims() != null) {
                pdf.add(etims(writer, doc.etims()));
            }
            if (doc.signed() != null) {
                pdf.add(signed(doc.signed()));
            }
            if (doc.signatures() != null && !doc.signatures().isEmpty()) {
                pdf.add(signatures(doc.signatures()));
            }
        } finally {
            pdf.close();
        }
        return out.toByteArray();
    }

    // ---------------------------------------------------------------------------------

    private PdfPTable header(PrintableDocument doc) {
        var c = doc.company();
        PdfPTable t = new PdfPTable(new float[] {1.1f, 1f});
        t.setWidthPercentage(100);

        PdfPCell logoCell = plain();
        logoCell.setVerticalAlignment(Element.ALIGN_MIDDLE);
        Image logo = logo(c.logo());
        if (logo != null) {
            logo.scaleToFit(210, 78);
            logoCell.addElement(logo);
        } else {
            logoCell.addElement(new Paragraph(c.name(), new Font(Font.HELVETICA, 16, Font.BOLD, ACCENT)));
        }
        t.addCell(logoCell);

        PdfPCell details = plain();
        details.setHorizontalAlignment(Element.ALIGN_RIGHT);
        details.setVerticalAlignment(Element.ALIGN_MIDDLE);
        Paragraph p = new Paragraph();
        p.setAlignment(Element.ALIGN_RIGHT);
        p.setLeading(12);
        p.add(new Chunk(c.name() + "\n", COMPANY));
        StringBuilder lines = new StringBuilder();
        if (has(c.address())) {
            lines.append(c.address().strip()).append('\n');
        }
        appendJoined(lines, " · ", c.phone(), c.email());
        appendJoined(lines, "", c.website());
        if (has(c.taxPin())) {
            lines.append(c.taxIdLabel()).append(": ").append(c.taxPin()).append('\n');
        }
        p.add(new Chunk(lines.toString(), SMALL));
        details.addElement(p);
        t.addCell(details);
        return t;
    }

    private PdfPTable partyAndFields(PrintableDocument doc) {
        PdfPTable t = new PdfPTable(new float[] {1.15f, 1f});
        t.setWidthPercentage(100);
        t.setSpacingAfter(14);

        PdfPCell left = plain();
        Paragraph title = new Paragraph(doc.title(), TITLE);
        title.setSpacingAfter(8);
        left.addElement(title);
        if (doc.party() != null) {
            left.addElement(new Paragraph(doc.partyHeading().toUpperCase(), LABEL));
            var party = doc.party();
            Paragraph p = new Paragraph();
            p.setLeading(12);
            p.add(new Chunk(party.name() + "\n", BOLD));
            StringBuilder s = new StringBuilder();
            if (has(party.address())) {
                s.append(party.address().strip()).append('\n');
            }
            appendJoined(s, " · ", party.phone(), party.email());
            if (has(party.taxPin())) {
                s.append(doc.company().taxIdLabel()).append(": ").append(party.taxPin()).append('\n');
            }
            p.add(new Chunk(s.toString(), BODY));
            left.addElement(p);
        }
        t.addCell(left);

        PdfPTable fields = new PdfPTable(new float[] {1f, 1.25f});
        fields.setWidthPercentage(100);
        List<Field> all = new ArrayList<>();
        all.add(new Field("Number", doc.number()));
        all.addAll(doc.fields());
        for (Field f : all) {
            if (!has(f.value())) {
                continue;
            }
            PdfPCell label = plain();
            label.setPhrase(new Phrase(f.label(), SMALL));
            label.setPaddingBottom(4);
            fields.addCell(label);
            PdfPCell value = plain();
            value.setPhrase(new Phrase(f.value(), "Number".equals(f.label()) ? BOLD : BODY));
            value.setHorizontalAlignment(Element.ALIGN_RIGHT);
            value.setPaddingBottom(4);
            fields.addCell(value);
        }
        PdfPCell right = plain();
        right.setPaddingLeft(30);
        right.setPaddingTop(4);
        right.addElement(fields);
        t.addCell(right);
        return t;
    }

    private PdfPTable lines(PrintableDocument doc) {
        boolean anyDiscount = doc.lines().stream().anyMatch(l -> has(l.discount()));
        float[] widths = anyDiscount
                ? new float[] {0.35f, 3.6f, 0.75f, 1.2f, 0.65f, 0.85f, 1.35f}
                : new float[] {0.35f, 4.25f, 0.75f, 1.2f, 0.85f, 1.35f};
        PdfPTable t = new PdfPTable(widths);
        t.setWidthPercentage(100);
        t.setHeaderRows(1);
        List<String> heads = new ArrayList<>(List.of("#", "Description", "Qty", "Unit price"));
        if (anyDiscount) {
            heads.add("Disc.");
        }
        heads.add(doc.company().taxName());
        heads.add("Amount (" + doc.currency() + ")");
        for (int i = 0; i < heads.size(); i++) {
            t.addCell(headCell(heads.get(i), i >= 2));
        }
        for (var line : doc.lines()) {
            t.addCell(bodyCell(line.number(), false));
            PdfPCell description = bodyCell(null, false);
            Phrase ph = new Phrase();
            if (has(line.itemCode())) {
                ph.add(new Chunk(line.itemCode() + "  ", SMALL));
            }
            ph.add(new Chunk(line.description(), BODY));
            description.setPhrase(ph);
            t.addCell(description);
            t.addCell(bodyCell(line.quantity(), true));
            t.addCell(bodyCell(line.unitPrice(), true));
            if (anyDiscount) {
                t.addCell(bodyCell(line.discount(), true));
            }
            t.addCell(bodyCell(line.tax(), true));
            t.addCell(bodyCell(line.amount(), true));
        }
        return t;
    }

    private PdfPTable table(PrintableDocument.Table table) {
        int n = table.columns().size();
        float[] widths = new float[n];
        for (int i = 0; i < n; i++) {
            widths[i] = i == 0 ? 2f : 1f;
        }
        PdfPTable t = new PdfPTable(widths);
        t.setWidthPercentage(100);
        t.setHeaderRows(1);
        if (has(table.heading())) {
            PdfPCell h = plain();
            h.setColspan(n);
            h.setPhrase(new Phrase(table.heading().toUpperCase(), LABEL));
            h.setPaddingBottom(5);
            t.addCell(h);
            t.setHeaderRows(2);
        }
        for (int i = 0; i < n; i++) {
            t.addCell(headCell(table.columns().get(i), i > 0));
        }
        for (var row : table.rows()) {
            for (int i = 0; i < n; i++) {
                t.addCell(bodyCell(i < row.size() ? row.get(i) : "", i > 0));
            }
        }
        return t;
    }

    private PdfPTable totals(PrintableDocument doc) {
        PdfPTable outer = new PdfPTable(new float[] {1.3f, 1f});
        outer.setWidthPercentage(100);
        outer.setSpacingBefore(8);
        outer.setKeepTogether(true);
        outer.addCell(plain());

        PdfPTable t = new PdfPTable(new float[] {1.2f, 1f});
        t.setWidthPercentage(100);
        var totals = doc.totals();
        for (int i = 0; i < totals.size(); i++) {
            boolean last = i == totals.size() - 1;
            boolean total = last || totals.get(i).label().startsWith("Total");
            Font font = last ? TOTAL : total ? BOLD : BODY;
            PdfPCell label = plain();
            label.setPhrase(new Phrase(totals.get(i).label(), last ? TOTAL : total ? BOLD : SMALL));
            PdfPCell value = plain();
            value.setPhrase(new Phrase(totals.get(i).value(), font));
            value.setHorizontalAlignment(Element.ALIGN_RIGHT);
            for (PdfPCell c : List.of(label, value)) {
                c.setPaddingTop(last ? 6 : 3);
                c.setPaddingBottom(last ? 6 : 3);
                if (last) {
                    c.setBackgroundColor(SHADE);
                    c.setBorder(Rectangle.TOP);
                    c.setBorderColor(ACCENT);
                    c.setBorderWidth(1f);
                }
            }
            label.setPaddingLeft(6);
            value.setPaddingRight(6);
            t.addCell(label);
            t.addCell(value);
        }
        PdfPCell holder = plain();
        holder.addElement(t);
        outer.addCell(holder);
        return outer;
    }

    private Paragraph section(String heading, String text) {
        Paragraph p = new Paragraph();
        p.setSpacingBefore(12);
        p.setLeading(12);
        p.add(new Chunk(heading + "\n", LABEL));
        p.add(new Chunk(text.strip(), BODY));
        return p;
    }

    private PdfPTable etims(PdfWriter writer, PrintableDocument.Etims etims) {
        Image qr = etims.verificationUrl() != null ? qrCode(writer, etims.verificationUrl(), 78) : null;
        PdfPTable t = new PdfPTable(qr != null ? new float[] {4f, 1f} : new float[] {1f});
        t.setWidthPercentage(100);
        t.setSpacingBefore(14);
        t.setKeepTogether(true);

        PdfPCell info = new PdfPCell();
        info.setBorderColor(RULE);
        info.setPadding(8);
        info.setBorder(qr != null ? Rectangle.LEFT | Rectangle.TOP | Rectangle.BOTTOM : Rectangle.BOX);
        Paragraph heading = new Paragraph(etims.heading().toUpperCase(), LABEL);
        heading.setSpacingAfter(4);
        info.addElement(heading);
        PdfPTable fields = new PdfPTable(new float[] {1f, 2.6f});
        fields.setWidthPercentage(100);
        for (Field f : etims.fields()) {
            if (!has(f.value())) {
                continue;
            }
            PdfPCell l = plain();
            l.setPhrase(new Phrase(f.label(), SMALL));
            l.setPaddingBottom(2);
            PdfPCell v = plain();
            v.setPhrase(new Phrase(f.value(), BODY));
            v.setPaddingBottom(2);
            fields.addCell(l);
            fields.addCell(v);
        }
        info.addElement(fields);
        if (has(etims.note())) {
            Paragraph note = new Paragraph(etims.note(), SMALL);
            note.setSpacingBefore(4);
            info.addElement(note);
        }
        t.addCell(info);
        if (qr != null) {
            PdfPCell q = new PdfPCell(qr, false);
            q.setBorderColor(RULE);
            q.setBorder(Rectangle.RIGHT | Rectangle.TOP | Rectangle.BOTTOM);
            q.setHorizontalAlignment(Element.ALIGN_CENTER);
            q.setVerticalAlignment(Element.ALIGN_MIDDLE);
            q.setPadding(6);
            t.addCell(q);
        }
        return t;
    }

    private PdfPTable signed(PrintableDocument.Signed signed) {
        PdfPTable t = new PdfPTable(new float[] {1f, 1f});
        t.setWidthPercentage(100);
        t.setSpacingBefore(20);
        t.setKeepTogether(true);
        PdfPCell c = plain();
        c.addElement(new Paragraph(signed.heading().toUpperCase(), LABEL));
        Image img = logo(signed.image());
        if (img != null) {
            img.scaleToFit(200, 70);
            c.addElement(img);
        }
        PdfPTable line = new PdfPTable(1);
        line.setWidthPercentage(100);
        PdfPCell l = new PdfPCell(new Phrase(signed.name() + (has(signed.detail()) ? "  ·  " + signed.detail() : ""), BODY));
        l.setBorder(Rectangle.TOP);
        l.setBorderColor(MUTED);
        l.setPaddingTop(4);
        line.addCell(l);
        c.addElement(line);
        t.addCell(c);
        t.addCell(plain());
        return t;
    }

    private PdfPTable signatures(List<String> labels) {
        PdfPTable t = new PdfPTable(labels.size());
        t.setWidthPercentage(100);
        t.setSpacingBefore(34);
        t.setKeepTogether(true);
        for (String label : labels) {
            PdfPCell c = plain();
            c.setPaddingRight(24);
            PdfPTable line = new PdfPTable(1);
            line.setWidthPercentage(100);
            PdfPCell l = new PdfPCell(new Phrase(label + "  ·  Signature and date", SMALL));
            l.setBorder(Rectangle.TOP);
            l.setBorderColor(MUTED);
            l.setPaddingTop(4);
            line.addCell(l);
            c.addElement(line);
            t.addCell(c);
        }
        return t;
    }

    // ---------------------------------------------------------------------------------

    /** Page footer, page numbers and the watermark. */
    private static final class Decorations extends PdfPageEventHelper {
        private final PrintableDocument doc;
        private final BaseFont font = font(BaseFont.HELVETICA);
        private final BaseFont bold = font(BaseFont.HELVETICA_BOLD);
        private PdfTemplate pageCount;

        Decorations(PrintableDocument doc) {
            this.doc = doc;
        }

        @Override
        public void onOpenDocument(PdfWriter writer, Document document) {
            pageCount = writer.getDirectContent().createTemplate(30, 10);
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            PdfContentByte cb = writer.getDirectContent();
            Rectangle page = document.getPageSize();
            if (doc.watermark() != null) {
                PdfContentByte under = writer.getDirectContentUnder();
                under.saveState();
                PdfGState gs = new PdfGState();
                gs.setFillOpacity(0.08f);
                under.setGState(gs);
                under.beginText();
                under.setColorFill(Color.BLACK);
                under.setFontAndSize(bold, 110);
                under.showTextAligned(Element.ALIGN_CENTER, doc.watermark(), page.getWidth() / 2, page.getHeight() / 2, 45);
                under.endText();
                under.restoreState();
            }
            float y = 30;
            cb.saveState();
            cb.setColorStroke(RULE);
            cb.setLineWidth(0.5f);
            cb.moveTo(document.left(), y + 12);
            cb.lineTo(document.right(), y + 12);
            cb.stroke();
            cb.beginText();
            cb.setColorFill(MUTED);
            cb.setFontAndSize(font, 7.5f);
            cb.showTextAligned(Element.ALIGN_LEFT, doc.company().name() + "  ·  " + doc.title() + " " + doc.number(),
                    document.left(), y, 0);
            String pageText = "Page " + writer.getPageNumber() + " of ";
            float textWidth = font.getWidthPoint(pageText, 7.5f);
            float x = document.right() - textWidth - 12;
            cb.showTextAligned(Element.ALIGN_LEFT, pageText, x, y, 0);
            cb.endText();
            cb.addTemplate(pageCount, x + textWidth, y);
            cb.restoreState();
        }

        @Override
        public void onCloseDocument(PdfWriter writer, Document document) {
            pageCount.beginText();
            pageCount.setColorFill(MUTED);
            pageCount.setFontAndSize(font, 7.5f);
            // By now the writer has moved past the last page.
            pageCount.showText(String.valueOf(writer.getPageNumber() - 1));
            pageCount.endText();
        }
    }

    private static BaseFont font(String name) {
        try {
            return BaseFont.createFont(name, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Draws the QR code as vector squares, so no bitmap is held in memory. */
    private static Image qrCode(PdfWriter writer, String text, float size) {
        try {
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
                    Map.of(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M, EncodeHintType.MARGIN, 0));
            PdfTemplate tpl = writer.getDirectContent().createTemplate(m.getWidth(), m.getHeight());
            tpl.setColorFill(Color.BLACK);
            for (int y = 0; y < m.getHeight(); y++) {
                for (int x = 0; x < m.getWidth(); x++) {
                    if (m.get(x, y)) {
                        tpl.rectangle(x, m.getHeight() - y - 1, 1, 1);
                    }
                }
            }
            tpl.fill();
            Image img = Image.getInstance(tpl);
            img.scaleAbsolute(size, size);
            return img;
        } catch (WriterException | org.openpdf.text.BadElementException e) {
            return null;
        }
    }

    private static Image logo(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        try {
            return Image.getInstance(bytes);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Paragraph rule(float before, float after) {
        Paragraph p = new Paragraph();
        p.setSpacingBefore(before);
        p.setSpacingAfter(after);
        PdfPTable line = new PdfPTable(1);
        line.setWidthPercentage(100);
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.BOTTOM);
        c.setBorderColor(ACCENT);
        c.setBorderWidth(1.2f);
        c.setFixedHeight(1);
        line.addCell(c);
        p.add(line);
        return p;
    }

    private static PdfPCell plain() {
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.NO_BORDER);
        c.setPadding(0);
        return c;
    }

    private static PdfPCell headCell(String text, boolean right) {
        PdfPCell c = new PdfPCell(new Phrase(text, HEAD));
        c.setBackgroundColor(ACCENT);
        c.setBorder(Rectangle.NO_BORDER);
        c.setPadding(5);
        c.setHorizontalAlignment(right ? Element.ALIGN_RIGHT : Element.ALIGN_LEFT);
        return c;
    }

    private static PdfPCell bodyCell(String text, boolean right) {
        PdfPCell c = new PdfPCell(new Phrase(text == null ? "" : text, BODY));
        c.setBorder(Rectangle.BOTTOM);
        c.setBorderColor(RULE);
        c.setBorderWidth(0.5f);
        c.setPadding(5);
        c.setHorizontalAlignment(right ? Element.ALIGN_RIGHT : Element.ALIGN_LEFT);
        return c;
    }

    private static void appendJoined(StringBuilder sb, String sep, String... parts) {
        List<String> present = new ArrayList<>();
        for (String p : parts) {
            if (has(p)) {
                present.add(p.strip());
            }
        }
        if (!present.isEmpty()) {
            sb.append(String.join(sep, present)).append('\n');
        }
    }

    static boolean has(String s) {
        return s != null && !s.isBlank();
    }
}
