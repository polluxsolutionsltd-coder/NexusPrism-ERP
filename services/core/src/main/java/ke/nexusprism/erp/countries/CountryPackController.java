package ke.nexusprism.erp.countries;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The countries the ERP supports, for the company form and the tax code pickers. */
@RestController
@RequestMapping("/api/v1/country-packs")
public class CountryPackController {

    @GetMapping
    public List<CountryPack> list() {
        return CountryPacks.all();
    }
}
