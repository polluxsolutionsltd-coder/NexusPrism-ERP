package ke.nexusprism.erp.countries;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import ke.nexusprism.erp.countries.CountryPack.TaxCategory;

/**
 * The countries the ERP knows. Rates checked in December 2026; a change in the law is a new
 * release. Any other country gets a generic pack with no standard rate, so documents there
 * can only be exempt, zero-rated or outside tax until a pack is added.
 */
public final class CountryPacks {

    private static final Map<String, CountryPack> PACKS = new LinkedHashMap<>();

    static {
        add(new CountryPack("KE", "Kenya", "KES", "VAT", "KRA PIN", "Kenya Revenue Authority (KRA)",
                categories("VAT", "0.16", "0.08"), "KRA eTIMS", true, true,
                "VAT 16%, 8% on petroleum products. eTIMS signing and statutory payroll (PAYE, NSSF, SHIF, "
                        + "Housing Levy, NITA) are built in."));
        add(new CountryPack("UG", "Uganda", "UGX", "VAT", "TIN", "Uganda Revenue Authority (URA)",
                categories("VAT", "0.18", null), "URA EFRIS", false, true,
                "VAT 18%. EFRIS fiscal invoices are issued outside the ERP for now. Payroll: PAYE and NSSF."));
        add(new CountryPack("TZ", "Tanzania", "TZS", "VAT", "TIN", "Tanzania Revenue Authority (TRA)",
                categories("VAT", "0.18", null), "TRA VFD/EFD", false, true,
                "VAT 18% on the mainland. Zanzibar's 15% rate and the planned 16% rate for electronic B2C "
                        + "payments are not covered. Fiscal receipts (VFD/EFD) are issued outside the ERP for now. "
                        + "Payroll: PAYE, NSSF, SDL and WCF."));
        add(new CountryPack("RW", "Rwanda", "RWF", "VAT", "TIN", "Rwanda Revenue Authority (RRA)",
                categories("VAT", "0.18", null), "RRA EBM", false, true,
                "VAT 18%. EBM receipts are issued outside the ERP for now. Payroll: PAYE, RSSB pension, maternity, "
                        + "occupational hazards and CBHI."));
        add(new CountryPack("ET", "Ethiopia", "ETB", "VAT", "TIN", "Ministry of Revenues",
                categories("VAT", "0.15", null), null, false, true, "VAT 15%. Payroll: employment income tax and pension."));
        add(new CountryPack("DJ", "Djibouti", "DJF", "TVA", "NIF", "Direction des Impôts",
                categories("TVA", "0.10", null), null, false, false, "TVA 10%."));
        // Somaliland has no ISO country code; XS is from the user-assigned range.
        add(new CountryPack("XS", "Somaliland", "USD", "GST", "TIN", "Ministry of Finance Development",
                categories("GST", "0.05", null), null, false, false,
                "GST 5%. A cut to 2.5% has been announced but has no start date yet."));
    }

    private CountryPacks() {
    }

    private static void add(CountryPack pack) {
        PACKS.put(pack.code(), pack);
    }

    private static List<TaxCategory> categories(String tax, String standard, String reduced) {
        List<TaxCategory> list = new ArrayList<>();
        list.add(new TaxCategory("A", "Exempt", BigDecimal.ZERO, true));
        list.add(standard == null
                ? new TaxCategory("B", "Standard", BigDecimal.ZERO, false)
                : new TaxCategory("B", tax + " " + percent(standard), new BigDecimal(standard), true));
        list.add(new TaxCategory("C", "Zero-rated", BigDecimal.ZERO, true));
        list.add(new TaxCategory("D", "Non-" + tax, BigDecimal.ZERO, true));
        list.add(reduced == null
                ? new TaxCategory("E", "Reduced", BigDecimal.ZERO, false)
                : new TaxCategory("E", tax + " " + percent(reduced), new BigDecimal(reduced), true));
        return List.copyOf(list);
    }

    private static String percent(String rate) {
        return new BigDecimal(rate).movePointRight(2).stripTrailingZeros().toPlainString() + "%";
    }

    public static List<CountryPack> all() {
        return List.copyOf(PACKS.values());
    }

    public static boolean known(String countryCode) {
        return countryCode != null && PACKS.containsKey(countryCode.toUpperCase(Locale.ROOT));
    }

    /** The pack for a country; a generic one, with no standard rate, for a country not covered. */
    public static CountryPack of(String countryCode) {
        String code = countryCode == null ? "" : countryCode.trim().toUpperCase(Locale.ROOT);
        CountryPack pack = PACKS.get(code);
        if (pack != null) {
            return pack;
        }
        return new CountryPack(code, code, null, "Tax", "Tax number", "the tax authority",
                categories("Tax", null, null), null, false, false,
                "No country pack yet: only exempt, zero-rated and non-taxable lines are possible.");
    }
}
