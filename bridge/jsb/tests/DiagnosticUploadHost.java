package com.cocos.game;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.GZIPInputStream;
import org.json.JSONObject;

/** Synthetic requests only. No real network and no personal logs. */
public final class DiagnosticUploadHost {
    private static final String BASE = "https://diagnostics.invalid";
    private static final String ID = "db35460e-7829-4f9f-a926-f9323c0c8f16";
    private static final String RECEIPT = "{\"reportId\":\"" + ID + "\",\"expiresAt\":\"2027-01-01T00:00:00Z\"}";
    private static final String CERT = String.join("", java.util.Collections.nCopies(64, "a"));
    private static int requests, status = 201;
    private static String receipt = RECEIPT;
    private static Wire last;

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static class Wire extends HttpURLConnection {
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        boolean closed;
        Wire(URL u) {
            super(u);
            check(u.toString().equals(BASE + "/api/v1/diagnostics/logs"), "unexpected destination");
            requests++;
            last = this;
        }
        @Override public void disconnect() { closed = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() {}
        @Override public OutputStream getOutputStream() { return body; }
        @Override public int getResponseCode() throws IOException {
            check(!getInstanceFollowRedirects() && !getUseCaches() && "POST".equals(getRequestMethod()), "POST policy");
            check(getRequestProperty("Authorization") == null && getRequestProperty("Cookie") == null, "credential leak");
            check("application/gzip".equals(getRequestProperty("Content-Type"))
                    && getRequestProperty("Content-Encoding") == null && body.size() == fixedContentLength, "body");
            check("com.example.lab".equals(getRequestProperty("X-RM-Package"))
                    && "0.521".equals(getRequestProperty("X-RM-Version"))
                    && "521".equals(getRequestProperty("X-RM-Version-Code"))
                    && CERT.equals(getRequestProperty("X-RM-Signing-Cert-Sha256")), "identity");
            if (status == 0) throw new SocketTimeoutException();
            return status;
        }
        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream(receipt.getBytes(StandardCharsets.UTF_8));
        }
        String expanded() throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream input = new GZIPInputStream(new ByteArrayInputStream(body.toByteArray()))) {
                byte[] buffer = new byte[4096];
                for (int n; (n = input.read(buffer)) != -1;) out.write(buffer, 0, n);
            }
            return out.toString("UTF-8");
        }
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> "https".equals(protocol) ? new URLStreamHandler() {
            protected URLConnection openConnection(URL url) { throw new AssertionError("proxy"); }
            protected URLConnection openConnection(URL url, Proxy proxy) {
                check(proxy == Proxy.NO_PROXY, "unexpected proxy");
                return new Wire(url);
            }
        } : null);
        File root = new File(args[0]), cache = new File(root, "upload-cache");
        check(cache.mkdir(), "cache");
        JSONObject identity = new JSONObject().put("packageName", "com.example.lab")
                .put("clientVersion", "0.521").put("clientVersionCode", 521).put("signingCertSha256", CERT);
        try {
            new Rm64DiagnosticUpload("http://diagnostics.invalid", identity);
            throw new AssertionError("cleartext allowed");
        } catch (IOException expected) { }
        Rm64DiagnosticUpload target = new Rm64DiagnosticUpload(BASE, identity);
        try (Rm64ApplicationLog log = new Rm64ApplicationLog(new File(root, "logs"), 512)) {
            try { target.send(log, cache); throw new AssertionError("empty archive"); }
            catch (Rm64DiagnosticUpload.Rejected expected) { }
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < 80; i++) {
                String line = "日志 " + i + " trace\n";
                text.append(line);
                log.append(i, line);
            }
            log.append(99, "Authorization: Bearer hidden1\n{\"refreshToken\":\"hidden2\"}\npassword=hidden3\n"
                    + "https://example.invalid/media?q=hidden4\nqqNumber=hidden5\n  at Frame.java:15\n");
            check(requests == 0 && !log.recent(40).contains("日志 0 "), "capture or preview sent data");
            check(target.send(log, cache).contains(ID) && requests == 1 && last.closed, "receipt");
            String result = last.expanded();
            check(result.startsWith(text.toString()) && result.endsWith("  at Frame.java:15\n"), "full archive");
            check(!result.contains("hidden") && log.recent(10).contains("hidden1"), "mask only outbound copy");
            for (int value : new int[]{0, 301, 307, 400, 403, 404, 413, 415, 429, 503}) {
                status = value;
                int before = requests;
                try { target.send(log, cache); throw new AssertionError("accepted " + value); }
                catch (IOException expected) { }
                check(requests == before + 1 && last.closed, "retry or connection leak");
            }
            status = 201;
            for (String invalid : new String[]{"{}", RECEIPT.replace(ID, "invalid"),
                    RECEIPT.replace("2027-01-01", "bad"), String.join("", java.util.Collections.nCopies(9000, "x"))}) {
                receipt = invalid;
                try { target.send(log, cache); throw new AssertionError("bad receipt"); }
                catch (IOException expected) { }
            }
            check(cache.list().length == 0, "leftover snapshots");
        }
        System.out.println("PASS manual report: full archive, redaction, no credentials, redirects, retry or persistent queue");
    }
}
