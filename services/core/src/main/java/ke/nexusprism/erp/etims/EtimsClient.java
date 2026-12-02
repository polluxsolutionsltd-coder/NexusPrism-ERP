package ke.nexusprism.erp.etims;

import java.util.Map;

/** Sends one sales or refund receipt to an eTIMS control unit. */
public interface EtimsClient {

    Result send(EtimsSettings settings, String sellerPin, Map<String, Object> salesRequest);

    /** {@code ok} false carries the control unit's error code and message. */
    record Result(boolean ok, String errorMessage, Map<String, Object> response, Long receiptNumber,
            Long totalReceiptNumber, String internalData, String receiptSignature, String sdcId, String mrcNumber) {

        public static Result failed(String message, Map<String, Object> response) {
            return new Result(false, message, response, null, null, null, null, null, null);
        }
    }
}
