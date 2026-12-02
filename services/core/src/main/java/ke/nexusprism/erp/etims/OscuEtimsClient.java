package ke.nexusprism.erp.etims;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Sends receipts to a KRA eTIMS Online Sales Control Unit using the OSCU
 * {@code saveTrnsSalesOsdc} operation. The device must already be initialised with KRA
 * (which issues the communication key stored in the company's settings).
 *
 * <p>Field names follow the KRA eTIMS OSCU specification. This path has not yet been run
 * against the KRA sandbox; do that before switching a company to OSCU in production.
 */
@Component
public class OscuEtimsClient implements EtimsClient {

    private static final String SUCCESS = "000";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper json;

    public OscuEtimsClient(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public Result send(EtimsSettings settings, String sellerPin, Map<String, Object> request) {
        String url = settings.baseUrl().replaceAll("/+$", "") + "/saveTrnsSalesOsdc";
        HttpResponse<String> response;
        try {
            response = http.send(HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(20))
                            .header("Content-Type", "application/json")
                            .header("tin", sellerPin)
                            .header("bhfId", settings.branchId())
                            .header("cmcKey", settings.cmcKey())
                            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(request)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            return Result.failed("Could not reach eTIMS: " + e.getMessage(), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failed("Interrupted while sending to eTIMS", null);
        } catch (IllegalArgumentException e) {
            return Result.failed("Invalid eTIMS address: " + e.getMessage(), null);
        }

        Map<String, Object> body;
        try {
            body = json.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
        } catch (RuntimeException e) {
            return Result.failed("eTIMS returned HTTP " + response.statusCode() + " with an unreadable body", null);
        }
        String code = String.valueOf(body.get("resultCd"));
        if (response.statusCode() != 200 || !SUCCESS.equals(code)) {
            return Result.failed("eTIMS error " + code + ": " + body.get("resultMsg"), body);
        }
        if (!(body.get("data") instanceof Map<?, ?> data) || data.get("rcptSign") == null) {
            return Result.failed("eTIMS accepted the receipt but returned no signature", body);
        }
        return new Result(true, null, body, toLong(data.get("rcptNo")), toLong(data.get("totRcptNo")),
                str(data.get("intrlData")), str(data.get("rcptSign")), str(data.get("sdcId")), str(data.get("mrcNo")));
    }

    private static Long toLong(Object o) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        try {
            return o == null ? null : Long.valueOf(o.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
