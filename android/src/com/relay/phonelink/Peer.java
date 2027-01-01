package com.relay.phonelink;

import android.os.Build;
import android.util.Base64;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.X509TrustManager;

final class Peer {
    final String host, name, pin, token;
    private final SSLContext tls;

    Peer(String host, String name, String pin, String token) throws Exception {
        if (!host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}:[0-9]{1,5}") ||
                !pin.matches("[0-9a-f]{64}")) {
            throw new IOException("The pairing code contains an invalid Wi-Fi address or identity");
        }
        String[] address = host.split(":");
        int port = Integer.parseInt(address[1]);
        if (port < 1 || port > 65535) throw new IOException("Invalid Wi-Fi port");
        String[] parts = address[0].split("\\.");
        int a = Integer.parseInt(parts[0]), b = Integer.parseInt(parts[1]);
        for (String part : parts) if (Integer.parseInt(part) > 255) throw new IOException("Invalid Wi-Fi address");
        if (!(a == 10 || a == 172 && b >= 16 && b <= 31 || a == 192 && b == 168))
            throw new IOException("Pairing requires a private Wi-Fi address");
        this.host = host;
        this.name = name;
        this.pin = pin;
        this.token = token;
        tls = SSLContext.getInstance("TLS");
        tls.init(null, new X509TrustManager[]{new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                throw new CertificateException("Client certificates are unavailable");
            }
            public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Missing PC identity");
                chain[0].checkValidity();
                try {
                    byte[] hash = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    byte[] expected = new byte[32];
                    for (int i = 0; i < expected.length; i++) expected[i] = (byte) Integer.parseInt(pin.substring(i * 2, i * 2 + 2), 16);
                    if (!MessageDigest.isEqual(hash, expected)) throw new CertificateException("The PC identity does not match the pairing code");
                } catch (Exception e) {
                    throw new CertificateException(e);
                }
            }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
    }

    HttpsURLConnection connection(String path, String method, String id) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL("https://" + host + path).openConnection(java.net.Proxy.NO_PROXY);
        connection.setSSLSocketFactory(tls.getSocketFactory());
        // The exact certificate is authenticated by the pin supplied during pairing.
        connection.setHostnameVerifier((hostname, session) -> host.startsWith(hostname + ":"));
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(7000);
        connection.setReadTimeout(45000);
        connection.setRequestMethod(method);
        connection.setRequestProperty("X-Phone-ID", id);
        if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
        return connection;
    }

    static Peer pair(String value, String id) throws Exception {
        if (!value.startsWith("PL1.") || value.length() > 4096)
            throw new IOException("Paste the full pairing code shown on the PC");
        JSONObject pairing = new JSONObject(new String(Base64.decode(value.substring(4), Base64.URL_SAFE), StandardCharsets.UTF_8));
        Peer unsigned = new Peer(pairing.getString("host"), pairing.getString("name"), pairing.getString("pin"), "");
        JSONObject payload = new JSONObject().put("ID", id).put("Name", Build.MANUFACTURER + " " + Build.MODEL).put("Code", pairing.getString("code"));
        HttpsURLConnection c = unsigned.connection("/pair", "POST", id);
        try {
            writeJson(c, payload);
            if (c.getResponseCode() != 200) throw new IOException("The PC rejected the pairing code. Generate a fresh code and try again.");
            JSONObject response = readJson(c);
            return new Peer(unsigned.host, unsigned.name, unsigned.pin, response.getString("token"));
        } finally { c.disconnect(); }
    }

    static void writeJson(HttpsURLConnection c, JSONObject value) throws Exception {
        byte[] data = value.toString().getBytes(StandardCharsets.UTF_8);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setFixedLengthStreamingMode(data.length);
        try (OutputStream out = c.getOutputStream()) { out.write(data); }
    }

    static JSONObject readJson(HttpsURLConnection c) throws Exception {
        try (InputStream in = c.getInputStream()) {
            java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int count; (count=in.read(buffer))!=-1; ) {
                if (data.size()+count>1<<20) throw new IOException("Invalid PC response");
                data.write(buffer,0,count);
            }
            return new JSONObject(new String(data.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    JSONObject encode() throws Exception {
        return new JSONObject().put("host", host).put("name", name).put("pin", pin).put("token", token);
    }

    static Peer decode(JSONObject data) throws Exception {
        return new Peer(data.getString("host"), data.getString("name"), data.getString("pin"), data.getString("token"));
    }
}
