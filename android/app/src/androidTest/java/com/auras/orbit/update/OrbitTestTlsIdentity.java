package com.auras.orbit.update;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

/** Ephemeral localhost identity for the TLS fixture. No key material is stored. */
final class OrbitTestTlsIdentity {
    final KeyStore keys;
    final X509Certificate certificate;
    private OrbitTestTlsIdentity(KeyStore keys, X509Certificate certificate) {
        this.keys = keys;
        this.certificate = certificate;
    }

    static OrbitTestTlsIdentity create(char[] password) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        byte[] algorithm = seq(hex("06092a864886f70d01010b"), hex("0500"));
        byte[] name = seq(der(0x31, seq(hex("0603550403"),
                der(0x0c, "localhost".getBytes(StandardCharsets.UTF_8)))));
        byte[] validity = seq(der(0x17, ascii("200101000000Z")), der(0x17, ascii("450101000000Z")));
        byte[] san = seq(hex("0603551d11"), der(0x04, seq(der(0x82, ascii("localhost")))));
        byte[] body = seq(der(0xa0, hex("020102")),
                der(0x02, new BigInteger(128, new SecureRandom()).add(BigInteger.ONE).toByteArray()),
                algorithm, name, validity, name, pair.getPublic().getEncoded(), der(0xa3, seq(san)));
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(body);
        byte[] signature = signer.sign();
        byte[] bits = new byte[signature.length + 1];
        System.arraycopy(signature, 0, bits, 1, signature.length);
        byte[] encoded = seq(body, algorithm, der(0x03, bits));
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(encoded));
        cert.verify(pair.getPublic());
        KeyStore keys = KeyStore.getInstance(KeyStore.getDefaultType());
        keys.load(null, null);
        keys.setKeyEntry("orbit-fixture", pair.getPrivate(), password, new Certificate[] {cert});
        return new OrbitTestTlsIdentity(keys, cert);
    }

    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
    private static byte[] hex(String value) {
        byte[] result = new byte[value.length() / 2];
        for (int i = 0; i < result.length; i++) result[i] = (byte)Integer.parseInt(value.substring(i*2,i*2+2),16);
        return result;
    }
    private static byte[] seq(byte[]... values) { return der(0x30, join(values)); }
    private static byte[] join(byte[]... values) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] value : values) out.write(value, 0, value.length);
        return out.toByteArray();
    }
    private static byte[] der(int tag, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (value.length < 128) out.write(value.length);
        else {
            int bytes = 0;
            for (int n = value.length; n > 0; n >>>= 8) bytes++;
            out.write(0x80 | bytes);
            for (int i = bytes - 1; i >= 0; i--) out.write(value.length >>> (8*i));
        }
        out.write(value, 0, value.length);
        return out.toByteArray();
    }
}
