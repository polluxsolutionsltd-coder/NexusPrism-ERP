package ke.nexusprism.erp.etims;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * A local stand-in for the KRA control unit, for training, demos and tests. It validates
 * the request the same way the live path would build it and returns a deterministic
 * signature. Receipts it signs are marked as simulated and have no legal effect.
 */
@Component
public class SimulatorEtimsClient implements EtimsClient {

    @Override
    public Result send(EtimsSettings settings, String sellerPin, Map<String, Object> request) {
        for (String field : new String[] {"tin", "bhfId", "invcNo", "rcptTyCd", "totAmt", "itemList"}) {
            if (request.get(field) == null) {
                return Result.failed("Simulator: missing field " + field, Map.of("resultCd", "910"));
            }
        }
        long invoiceNo = ((Number) request.get("invcNo")).longValue();
        String digest = sha256(request.toString());
        String signature = digest.substring(0, 16).toUpperCase();
        String internalData = digest.substring(16, 42).toUpperCase();
        String sdcId = "SIM-" + (settings.deviceSerial() == null ? "DEVICE" : settings.deviceSerial());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("rcptNo", invoiceNo);
        data.put("totRcptNo", invoiceNo);
        data.put("intrlData", internalData);
        data.put("rcptSign", signature);
        data.put("sdcId", sdcId);
        data.put("mrcNo", "SIMULATED");
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("resultCd", "000");
        response.put("resultMsg", "Simulated: not sent to KRA");
        response.put("data", data);
        return new Result(true, null, response, invoiceNo, invoiceNo, internalData, signature, sdcId, "SIMULATED");
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
