package ma.amcc;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Web Push message encryption (RFC 8291) and server identification (VAPID, RFC 8292). */
final class WebPush {
    static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    static final Base64.Decoder UNB64 = Base64.getUrlDecoder();

    private WebPush() {}

    static KeyPair newKeys() throws GeneralSecurityException {
        var g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    static byte[] encrypt(byte[] message, byte[] phoneKey, byte[] phoneAuth) throws GeneralSecurityException {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        return encrypt(message, phoneKey, phoneAuth, newKeys(), salt);
    }

    static byte[] encrypt(byte[] message, byte[] phoneKey, byte[] phoneAuth, KeyPair oneTime, byte[] salt) throws GeneralSecurityException {
        var ecdh = KeyAgreement.getInstance("ECDH");
        ecdh.init(oneTime.getPrivate());
        ecdh.doPhase(decode(phoneKey), true);
        byte[] ours = encode((ECPublicKey) oneTime.getPublic());
        byte[] secret = hkdf(phoneAuth, ecdh.generateSecret(), join(ascii("WebPush: info\0"), phoneKey, ours), 32);
        byte[] key = hkdf(salt, secret, ascii("Content-Encoding: aes128gcm\0"), 16);
        byte[] nonce = hkdf(salt, secret, ascii("Content-Encoding: nonce\0"), 12);
        var aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        byte[] header = ByteBuffer.allocate(21).put(salt).putInt(4096).put((byte) ours.length).array();
        return join(header, ours, aes.doFinal(join(message, new byte[] {2}))); // 2 marks the last record
    }

    /** Value of the Authorization header. */
    static String authorization(String audience, String subject, long expires, String publicKey, PrivateKey key) throws GeneralSecurityException {
        String token = B64.encodeToString(ascii("{\"typ\":\"JWT\",\"alg\":\"ES256\"}")) + "."
                + B64.encodeToString(ascii("{\"aud\":\"" + audience + "\",\"exp\":" + expires + ",\"sub\":\"" + subject + "\"}"));
        var s = Signature.getInstance("SHA256withECDSAinP1363Format");
        s.initSign(key);
        s.update(ascii(token));
        return "vapid t=" + token + "." + B64.encodeToString(s.sign()) + ", k=" + publicKey;
    }

    static byte[] encode(ECPublicKey key) {
        return join(new byte[] {4}, fixed(key.getW().getAffineX()), fixed(key.getW().getAffineY()));
    }

    static ECPublicKey decode(byte[] raw) throws GeneralSecurityException {
        if (raw.length != 65 || raw[0] != 4) throw new GeneralSecurityException("Not an uncompressed P-256 key");
        var point = new ECPoint(new BigInteger(1, Arrays.copyOfRange(raw, 1, 33)), new BigInteger(1, Arrays.copyOfRange(raw, 33, 65)));
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, curve()));
    }

    static ECParameterSpec curve() throws GeneralSecurityException {
        var p = AlgorithmParameters.getInstance("EC");
        p.init(new ECGenParameterSpec("secp256r1"));
        return p.getParameterSpec(ECParameterSpec.class);
    }

    /** One HKDF block is enough: no output here is longer than 32 bytes. */
    private static byte[] hkdf(byte[] salt, byte[] input, byte[] info, int length) throws GeneralSecurityException {
        return Arrays.copyOf(hmac(hmac(salt, input), join(info, new byte[] {1})), length);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] fixed(BigInteger n) {
        byte[] b = n.toByteArray(), out = new byte[32];
        int len = Math.min(b.length, 32);
        System.arraycopy(b, b.length - len, out, 32 - len, len);
        return out;
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] join(byte[]... parts) {
        var out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.writeBytes(p);
        return out.toByteArray();
    }
}
