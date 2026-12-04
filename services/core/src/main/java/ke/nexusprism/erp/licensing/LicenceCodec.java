package ke.nexusprism.erp.licensing;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import tools.jackson.databind.ObjectMapper;

/**
 * Writes and checks licence keys: {@code NPLIC1.<payload>.<signature>}, where the payload is the
 * licence as JSON and the signature is Ed25519 over {@code NPLIC1.<payload>}, both base64url.
 * Pollux signs with its private key; every installation checks with the public key built into the
 * app, so a licence cannot be changed or made up without that private key.
 */
public final class LicenceCodec {

    public static final String PREFIX = "NPLIC1";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder UNB64 = Base64.getUrlDecoder();

    private LicenceCodec() {
    }

    /** A licence key that is malformed, not signed by Pollux, or unreadable. */
    public static class InvalidLicenceException extends RuntimeException {
        public InvalidLicenceException(String message) {
            super(message);
        }
    }

    public static PublicKey publicKey(String base64) {
        try {
            return KeyFactory.getInstance("Ed25519")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64.strip())));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("The licence public key is not a valid Ed25519 key", e);
        }
    }

    public static PrivateKey privateKey(String base64) {
        try {
            return KeyFactory.getInstance("Ed25519")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64.strip())));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("The licence signing key is not a valid Ed25519 private key", e);
        }
    }

    public static String sign(Licence licence, PrivateKey key, ObjectMapper json) {
        String payload = B64.encodeToString(json.writeValueAsBytes(licence));
        String signed = PREFIX + "." + payload;
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(key);
            s.update(signed.getBytes(StandardCharsets.US_ASCII));
            return signed + "." + B64.encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not sign the licence", e);
        }
    }

    public static Licence verify(String text, PublicKey key, ObjectMapper json) {
        String compact = text == null ? "" : text.replaceAll("\\s+", "");
        String[] parts = compact.split("\\.");
        if (parts.length != 3 || !parts[0].equals(PREFIX)) {
            throw new InvalidLicenceException("This is not a NexusPrism licence key. It starts with " + PREFIX + ".");
        }
        boolean valid;
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(key);
            s.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            valid = s.verify(UNB64.decode(parts[2]));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            valid = false;
        }
        if (!valid) {
            throw new InvalidLicenceException(
                    "This licence key was not issued by Pollux, or it was changed after it was issued.");
        }
        Licence licence;
        try {
            licence = json.readValue(UNB64.decode(parts[1]), Licence.class);
        } catch (RuntimeException e) {
            throw new InvalidLicenceException("This licence key cannot be read.");
        }
        if (licence.customer() == null || licence.expiresOn() == null) {
            throw new InvalidLicenceException("This licence key is incomplete.");
        }
        return licence;
    }
}
