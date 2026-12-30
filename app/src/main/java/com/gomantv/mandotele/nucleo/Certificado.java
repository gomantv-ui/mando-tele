package com.gomantv.mandotele.nucleo;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** Identidad propia de la app: la tele la recuerda al vincular el mando. */
final class Certificado {
    private static final char[] CLAVE = "mando".toCharArray();
    final X509Certificate cert;
    final SSLSocketFactory fabrica;

    Certificado(File archivo) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        if (archivo.exists()) {
            try (InputStream in = new FileInputStream(archivo)) {
                ks.load(in, CLAVE);
            }
        } else {
            ks.load(null, null);
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            KeyPair par = g.generateKeyPair();
            ks.setKeyEntry("mando", par.getPrivate(), CLAVE, new Certificate[]{crear(par)});
            try (OutputStream o = new FileOutputStream(archivo)) {
                ks.store(o, CLAVE);
            }
        }
        cert = (X509Certificate) ks.getCertificate("mando");
        KeyManagerFactory k = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        k.init(ks, CLAVE);
        SSLContext c = SSLContext.getInstance("TLS");
        // La tele usa un certificado hecho por ella misma. Solo se conecta con este mismo aparato.
        c.init(k.getKeyManagers(), new TrustManager[]{new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] x, String s) {
            }

            public void checkServerTrusted(X509Certificate[] x, String s) {
            }

            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }}, null);
        fabrica = c.getSocketFactory();
    }

    private static X509Certificate crear(KeyPair par) throws Exception {
        byte[] alg = der(0x30, new byte[]{6, 9, 0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 1, 1, 11, 5, 0});
        byte[] nombre = der(0x30, der(0x31, der(0x30,
                new byte[]{6, 3, 0x55, 4, 3}, der(0x0C, "atvremote".getBytes(StandardCharsets.US_ASCII)))));
        byte[] validez = der(0x30, der(0x17, "250101000000Z".getBytes(StandardCharsets.US_ASCII)),
                der(0x17, "491231235959Z".getBytes(StandardCharsets.US_ASCII)));
        byte[] tbs = der(0x30, der(0xA0, new byte[]{2, 1, 2}),
                der(2, new BigInteger(64, new SecureRandom()).add(BigInteger.ONE).toByteArray()),
                alg, nombre, validez, nombre, par.getPublic().getEncoded());
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(par.getPrivate());
        s.update(tbs);
        byte[] todo = der(0x30, tbs, alg, der(3, new byte[]{0}, s.sign()));
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(todo));
    }

    private static byte[] der(int tipo, byte[]... partes) {
        ByteArrayOutputStream c = new ByteArrayOutputStream();
        for (byte[] p : partes) c.write(p, 0, p.length);
        int n = c.size();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tipo);
        if (n < 128) o.write(n);
        else if (n < 256) {
            o.write(0x81);
            o.write(n);
        } else {
            o.write(0x82);
            o.write(n >> 8);
            o.write(n);
        }
        o.write(c.toByteArray(), 0, n);
        return o.toByteArray();
    }
}
