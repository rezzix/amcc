package ma.amcc;

import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** RFC 6238 one-time codes (SHA-1, 6 digits, 30 s), as used by all authenticator apps. */
final class Totp {
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private Totp() {}

    static String newSecret() {
        var random = new SecureRandom();
        var sb = new StringBuilder();
        for (int i = 0; i < 32; i++) sb.append(BASE32.charAt(random.nextInt(32)));
        return sb.toString();
    }

    static String uri(String secret, String email) {
        return "otpauth://totp/AMCC:" + URLEncoder.encode(email, StandardCharsets.UTF_8)
                + "?secret=" + secret + "&issuer=AMCC";
    }

    static String code(String secret, long step) {
        try {
            var mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(decode(secret), "HmacSHA1"));
            byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int o = h[h.length - 1] & 0xf;
            int n = ByteBuffer.wrap(h, o, 4).getInt() & 0x7fffffff;
            return "%06d".formatted(n % 1_000_000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Returns the matching time step (one step of clock drift allowed), or -1. */
    static long match(String secret, String code, long now) {
        for (long step = now / 30 - 1; step <= now / 30 + 1; step++) {
            if (MessageDigest.isEqual(code(secret, step).getBytes(), code.getBytes())) return step;
        }
        return -1;
    }

    private static byte[] decode(String s) {
        var out = ByteBuffer.allocate(s.length() * 5 / 8);
        int buffer = 0, bits = 0;
        for (char c : s.toCharArray()) {
            buffer = (buffer << 5) | BASE32.indexOf(c);
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                out.put((byte) (buffer >> bits));
            }
        }
        return out.array();
    }
}
