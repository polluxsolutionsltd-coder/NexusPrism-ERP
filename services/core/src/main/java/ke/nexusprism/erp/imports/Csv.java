package ke.nexusprism.erp.imports;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads a CSV file as saved by Excel, Google Sheets or LibreOffice: commas or semicolons, quoted
 * fields with doubled quotes, any line ending, and a byte-order mark. The first row names the
 * columns; names are matched without regard to case, spaces or underscores.
 */
final class Csv {

    record Row(int number, Map<String, String> values) {

        /** The trimmed value of a column, or null when it is missing or empty. */
        String get(String column) {
            String v = values.get(key(column));
            return v == null || v.isBlank() ? null : v.trim();
        }
    }

    private Csv() {
    }

    static String key(String header) {
        return header.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /** Rows after the header, numbered as a spreadsheet shows them (the header is row 1). Blank rows are left out. */
    static List<Row> parse(String text) {
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        char separator = separator(text);
        List<List<String>> records = records(text, separator);
        List<Row> rows = new ArrayList<>();
        if (records.isEmpty()) {
            return rows;
        }
        List<String> headers = records.getFirst().stream().map(Csv::key).toList();
        for (int i = 1; i < records.size(); i++) {
            List<String> r = records.get(i);
            if (r.stream().allMatch(String::isBlank)) {
                continue;
            }
            Map<String, String> values = new LinkedHashMap<>();
            for (int c = 0; c < headers.size(); c++) {
                if (!headers.get(c).isEmpty()) {
                    values.put(headers.get(c), c < r.size() ? r.get(c) : "");
                }
            }
            rows.add(new Row(i + 1, values));
        }
        return rows;
    }

    static List<String> headers(String text) {
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        List<List<String>> records = records(text, separator(text));
        return records.isEmpty() ? List.of() : records.getFirst().stream().map(Csv::key).toList();
    }

    /** Semicolons when the header line has more of them than commas (European spreadsheet settings). */
    private static char separator(String text) {
        int end = text.indexOf('\n');
        String first = end < 0 ? text : text.substring(0, end);
        long commas = first.chars().filter(c -> c == ',').count();
        long semicolons = first.chars().filter(c -> c == ';').count();
        return semicolons > commas ? ';' : ',';
    }

    private static List<List<String>> records(String text, char separator) {
        List<List<String>> records = new ArrayList<>();
        List<String> current = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean any = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
                any = true;
            } else if (ch == separator) {
                current.add(field.toString());
                field.setLength(0);
                any = true;
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                current.add(field.toString());
                records.add(current);
                current = new ArrayList<>();
                field.setLength(0);
                any = false;
            } else {
                field.append(ch);
                any = true;
            }
        }
        if (any || field.length() > 0) {
            current.add(field.toString());
            records.add(current);
        }
        return records;
    }
}
