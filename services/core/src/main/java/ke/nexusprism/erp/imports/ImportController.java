package ke.nexusprism.erp.imports;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Imports from CSV files. POST the file as the request body; apply=false checks it without saving. */
@RestController
@RequestMapping("/api/v1/imports")
public class ImportController {

    private final ImportService imports;

    public ImportController(ImportService imports) {
        this.imports = imports;
    }

    public record KindInfo(String kind, String permission, boolean perCompany, List<String> columns) {
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public List<KindInfo> kinds() {
        return Arrays.stream(ImportService.Kind.values())
                .map(k -> new KindInfo(k.name(), k.permission, k.perCompany, k.columns))
                .toList();
    }

    @PostMapping("/{kind}")
    @PreAuthorize("isAuthenticated()")
    public ImportService.Result run(@PathVariable String kind, @RequestBody(required = false) String csv,
            @RequestParam(required = false) UUID entityId, @RequestParam(required = false) LocalDate date,
            @RequestParam(defaultValue = "false") boolean apply) {
        return imports.run(ImportService.Kind.of(kind), csv, entityId, date, apply);
    }
}
