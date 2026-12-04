/*
 * NexusPrism licence tool: makes Pollux's licence key pair, and issues and checks licence keys
 * for on-premise installations, offline. Needs only Java 21:
 *
 *   java LicenceTool.java keygen <folder>
 *   java LicenceTool.java issue --key <private-key-file> --customer "Acme Ltd" --plan Enterprise \
 *        --expires 2027-12-31 [--users 50] [--companies 5] [--workspaces 1] [--white-label] \
 *        [--grace 14] [--support-until 2027-12-31] [--out acme.licence]
 *   java LicenceTool.java show <licence-key-or-file> [--public <public-key-file>]
 *
 * The key format matches ke.nexusprism.erp.licensing.LicenceCodec in the app:
 * NPLIC1.<base64url JSON>.<base64url Ed25519 signature over "NPLIC1.<base64url JSON>">.
 */

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class LicenceTool {

    private static final String PREFIX = "NPLIC1";

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            usage();
            return;
        }
        switch (args[0]) {
            case "keygen" -> keygen(args);
            case "issue" -> issue(options(args));
            case "show", "verify" -> show(args);
            default -> usage();
        }
    }

    private static void usage() {
        System.out.println("""
                Usage:
                  java LicenceTool.java keygen <folder>
                  java LicenceTool.java issue --key <private-key-file> --customer "Acme Ltd" --plan Enterprise \\
                       --expires 2027-12-31 [--users 50] [--companies 5] [--workspaces 1] [--white-label] \\
                       [--grace 14] [--support-until 2027-12-31] [--out acme.licence]
                  java LicenceTool.java show <licence-key-or-file> [--public <public-key-file>]""");
    }

    private static Map<String, String> options(String[] args) {
        Map<String, String> o = new HashMap<>();
        for (int i = 1; i < args.length; i++) {
            if (!args[i].startsWith("--")) {
                o.put("_", args[i]);
            } else if (args[i].equals("--white-label")) {
                o.put("white-label", "true");
            } else {
                o.put(args[i].substring(2), args[++i]);
            }
        }
        return o;
    }

    private static void keygen(String[] args) throws Exception {
        Path dir = Path.of(args.length > 1 ? args[1] : ".");
        Files.createDirectories(dir);
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path priv = dir.resolve("licence-private-key.txt");
        Path pub = dir.resolve("licence-public-key.txt");
        if (Files.exists(priv)) {
            throw new IllegalStateException(priv + " already exists. Refusing to overwrite a signing key.");
        }
        Files.writeString(priv, Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()));
        try {
            Files.setPosixFilePermissions(priv, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // Windows
        }
        Files.writeString(pub, Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
        System.out.println("Wrote " + priv + " (keep it secret and backed up) and " + pub + ".");
        System.out.println("Put the public key in services/core/src/main/resources/licensing/licence-public-key.txt");
    }

    private static String text(String value) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    private static String numberOrNull(String v) {
        return v == null ? "null" : String.valueOf(Integer.parseInt(v));
    }

    private static String dateOrNull(String v) {
        return v == null ? "null" : text(LocalDate.parse(v).toString());
    }

    private static void issue(Map<String, String> o) throws Exception {
        for (String required : new String[] {"key", "customer", "plan", "expires"}) {
            if (!o.containsKey(required)) {
                throw new IllegalArgumentException("--" + required + " is required");
            }
        }
        String keyText = Files.readString(Path.of(o.get("key"))).strip();
        var key = KeyFactory.getInstance("Ed25519")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(keyText)));
        String payload = "{"
                + "\"id\":" + text(UUID.randomUUID().toString())
                + ",\"customer\":" + text(o.get("customer"))
                + ",\"plan\":" + text(o.get("plan"))
                + ",\"maxUsers\":" + numberOrNull(o.get("users"))
                + ",\"maxCompanies\":" + numberOrNull(o.get("companies"))
                + ",\"maxWorkspaces\":" + numberOrNull(o.getOrDefault("workspaces", "1"))
                + ",\"whiteLabel\":" + o.containsKey("white-label")
                + ",\"issuedOn\":" + text(LocalDate.now(ZoneOffset.UTC).toString())
                + ",\"expiresOn\":" + dateOrNull(o.get("expires"))
                + ",\"graceDays\":" + numberOrNull(o.getOrDefault("grace", "14"))
                + ",\"supportUntil\":" + dateOrNull(o.get("support-until"))
                + "}";
        String signed = PREFIX + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(key);
        s.update(signed.getBytes(StandardCharsets.US_ASCII));
        String licence = signed + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(s.sign());
        if (o.containsKey("out")) {
            Files.writeString(Path.of(o.get("out")), licence + "\n");
            System.out.println("Wrote " + o.get("out"));
        }
        System.out.println(payload);
        System.out.println();
        System.out.println(licence);
    }

    private static void show(String[] args) throws Exception {
        Map<String, String> o = options(args);
        String input = o.get("_");
        if (input == null) {
            throw new IllegalArgumentException("Give a licence key or a file holding one");
        }
        String licence = Files.exists(Path.of(input)) ? Files.readString(Path.of(input)) : input;
        licence = licence.replaceAll("\\s+", "");
        String[] parts = licence.split("\\.");
        if (parts.length != 3 || !parts[0].equals(PREFIX)) {
            throw new IllegalArgumentException("Not a NexusPrism licence key");
        }
        System.out.println(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8));
        if (o.containsKey("public")) {
            var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(
                    Base64.getDecoder().decode(Files.readString(Path.of(o.get("public"))).strip())));
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(key);
            s.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            boolean ok = s.verify(Base64.getUrlDecoder().decode(parts[2]));
            System.out.println(ok ? "Signature: valid" : "Signature: NOT VALID");
            if (!ok) {
                System.exit(1);
            }
        }
    }
}
