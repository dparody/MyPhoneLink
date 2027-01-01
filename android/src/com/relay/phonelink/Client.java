package com.relay.phonelink;

import org.json.JSONObject;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.HttpsURLConnection;

final class Client implements Runnable {
    final Peer peer;
    private final MainActivity activity;
    private final PhoneData data;
    private final String phoneId;
    private final Thread thread;
    private boolean closed;

    Client(Peer peer, MainActivity activity, PhoneData data, String id) {
        this.peer = peer;
        this.activity = activity;
        this.data = data;
        phoneId = id;
        thread = new Thread(this, "MyPhoneLink Wi-Fi " + peer.name);
    }

    void start() { thread.start(); }

    synchronized void stop() {
        closed = true;
        thread.interrupt();
        // The worker closes the socket when it finishes or its read deadline expires.
    }

    private synchronized boolean isClosed() { return closed; }

    private synchronized HttpsURLConnection open(String route, String method) throws IOException {
        if (closed) throw new IOException("Connection paused");
        return peer.connection(route, method, phoneId);
    }

    public void run() {
        while (!isClosed()) {
            try {
                if (!activity.isVisible()) { Thread.sleep(500); continue; }
                JSONObject job = poll();
                if (job != null && !isClosed()) process(job);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                if (isClosed()) return;
                activity.peerState(this,"Waiting for PC");
                try { Thread.sleep(2500); }
                catch (InterruptedException ignored) { return; }
            }
        }
    }

    private JSONObject poll() throws Exception {
        HttpsURLConnection c = open("/poll", "GET");
        try {
            int status = c.getResponseCode();
            if (status == 401) {
                activity.peerState(this,"Pair again on this PC");
                Thread.sleep(7000);
                return null;
            }
            if (status != 200 && status != 204) throw new IOException("PC unavailable");
            activity.peerState(this,"Connected");
            return status == 200 ? Peer.readJson(c) : null;
        } finally { c.disconnect(); }
    }

    private void process(JSONObject job) throws Exception {
        String id = job.getString("id");
        if (!id.matches("[A-Za-z0-9_-]{43}")) throw new IOException("Invalid job");
        String route = "/job/" + id;
        String action = job.getString("action");
        JSONObject args = job.optJSONObject("args");
        if (args == null) args = new JSONObject();
        try {
            if (!activity.isVisible()) throw new IOException("Bring MyPhoneLink to the front on the phone and try again");
            if (action.equals("upload")) {
                activity.peerState(this,"Receiving " + args.optString("name"));
                stage(route,PhoneData.json(receive(route,args)));
            } else {
                if (action.equals("download")) activity.peerState(this,"Sending " + args.optString("name"));
                stage(route,data.action(action,args));
            }
            commit(route,null);
        } catch (Exception e) {
            if (!isClosed()) {
                String message = e.getMessage();
                if (e instanceof SecurityException) message = "Android denied access. Check MyPhoneLink permissions on the phone.";
                commit(route,message == null || message.trim().isEmpty() ? "Android could not complete the request" : message);
            }
        } finally {
            if (!isClosed()) activity.peerState(this,"Connected");
        }
    }

    private JSONObject receive(String route, JSONObject args) throws Exception {
        HttpsURLConnection c = open(route + "/upload","GET");
        try {
            if (c.getResponseCode() != 200) throw new IOException("The PC could not send this file");
            long expected = c.getContentLengthLong();
            if (expected < 0) throw new IOException("The PC did not provide a file length");
            try (InputStream in = new FilterInputStream(c.getInputStream()) {
                private long remaining = expected;
                @Override public int read(byte[] b, int offset, int length) throws IOException {
                    if (remaining == 0) return -1;
                    if (isClosed()) throw new IOException("Connection paused");
                    int n = super.read(b,offset,(int)Math.min(remaining,length));
                    if (n < 0) throw new IOException("The transfer ended early");
                    remaining -= n;
                    return n;
                }
                @Override public int read() throws IOException {
                    byte[] single = new byte[1];
                    return read(single,0,1) == -1 ? -1 : single[0] & 255;
                }
            }) {
                return data.receive(args,in);
            }
        } finally { c.disconnect(); }
    }

    private void stage(String route, PhoneData.Writer body) throws Exception {
        HttpsURLConnection c = open(route + "/result","POST");
        try {
            c.setDoOutput(true);
            c.setChunkedStreamingMode(64 * 1024);
            try (OutputStream out = c.getOutputStream()) {
                body.write(new java.io.FilterOutputStream(out) {
                    @Override public void write(byte[] b,int offset,int length) throws IOException {
                        if (isClosed()) throw new IOException("Connection paused");
                        out.write(b,offset,length);
                    }
                    @Override public void write(int b) throws IOException {
                        if (isClosed()) throw new IOException("Connection paused");
                        out.write(b);
                    }
                });
            }
            if (c.getResponseCode() != 204) throw new IOException("The PC could not receive the response");
        } finally { c.disconnect(); }
    }

    private void commit(String route, String error) throws Exception {
        byte[] bytes = error == null ? new byte[0] : error.getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection c = open(route + "/commit" + (error == null ? "" : "?error=1"),"POST");
        try {
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            if (c.getResponseCode() != 204) throw new IOException("The PC has closed the request");
        } finally { c.disconnect(); }
    }
}
