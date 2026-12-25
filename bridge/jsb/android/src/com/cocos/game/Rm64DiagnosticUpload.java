package com.cocos.game;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

/** One consent, one archive, one POST. No login, persistent outbox, redirects or retry. */
final class Rm64DiagnosticUpload {
    static final String PATH = "/api/v1/diagnostics/logs";
    private static final int RAW_LIMIT = 16 * 1024 * 1024;
    private static final int GZIP_LIMIT = 17 * 1024 * 1024;
    private static final Pattern SECRET = Pattern.compile(
            "(?i)\\b(?:authorization|cookie|set-cookie|password|passwd|access[_-]?token|refresh[_-]?token|token"
            + "|qq(?:number)?|installation[_-]?id|clientReportedIp|observedIp|api[_-]?key|secret|signature"
            + "|signedUrl|密码|令牌)[\"']?\\s*[:=]\\s*.*|\\bBearer\\s+.+");
    private static final Pattern QUERY = Pattern.compile("(?i)(https?://[^\\s?\"']+)\\?[^\\s\"']+");
    static final class Rejected extends IOException {
        private static final long serialVersionUID = 1L;
        Rejected(String reason) { super(reason); }
    }

    final String origin;
    private final String app, version, code, certificate;

    Rm64DiagnosticUpload(String origin, JSONObject installed) throws JSONException, IOException {
        if (!origin.startsWith("https://") && !origin.equals("http://127.0.0.1:18762"))
            throw new IOException("日志上报需要 HTTPS 服务器");
        this.origin = origin;
        app = installed.getString("packageName");
        version = installed.getString("clientVersion");
        code = Long.toString(installed.getLong("clientVersionCode"));
        certificate = installed.getString("signingCertSha256");
    }

    // A single handle per file lets the OS discard both snapshots even on process death.
    private static SeekableByteChannel scratch(File cache) throws IOException {
        return Files.newByteChannel(new File(cache, "rm64-log-" + UUID.randomUUID()).toPath(),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                StandardOpenOption.READ, StandardOpenOption.DELETE_ON_CLOSE);
    }

    String send(Rm64ApplicationLog archive, File cache) throws IOException {
        try (SeekableByteChannel packed = scratch(cache);
             GZIPOutputStream gzip = new GZIPOutputStream(Channels.newOutputStream(packed), 32768);
             BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(gzip, StandardCharsets.UTF_8))) {
            pack(archive, cache, writer);
            writer.flush();
            gzip.finish();
            if (packed.size() > GZIP_LIMIT) throw new Rejected("压缩包超过 17 MiB，请导出日志后联系管理员");
            packed.position(0);
            return post(Channels.newInputStream(packed), (int) packed.size());
        }
    }

    private static void pack(Rm64ApplicationLog archive, File cache, BufferedWriter writer) throws IOException {
        try (SeekableByteChannel raw = scratch(cache)) {
            // Hold the archive lock only for the local copy, never during compression or network I/O.
            archive.writeTo(Channels.newOutputStream(raw));
            if (raw.size() == 0) throw new Rejected("没有可上传的日志");
            if (raw.size() > RAW_LIMIT) throw new Rejected("日志超过 16 MiB，请导出日志后联系管理员");
            raw.position(0);
            try (BufferedReader lines = new BufferedReader(new InputStreamReader(
                    Channels.newInputStream(raw), StandardCharsets.UTF_8))) {
                for (String line; (line = lines.readLine()) != null;) {
                    String safe = SECRET.matcher(line).replaceFirst("[redacted]");
                    writer.write(QUERY.matcher(safe).replaceAll("$1?[redacted]"));
                    writer.write('\n');
                }
            }
        }
    }

    private String post(InputStream input, int length) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(origin + PATH).openConnection(Proxy.NO_PROXY);
        try {
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(10000);
            c.setReadTimeout(45000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(length);
            c.setRequestProperty("Content-Type", "application/gzip");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("X-RM-Package", app);
            c.setRequestProperty("X-RM-Version", version);
            c.setRequestProperty("X-RM-Version-Code", code);
            c.setRequestProperty("X-RM-Signing-Cert-Sha256", certificate);
            byte[] block = new byte[32768];
            try (OutputStream out = c.getOutputStream()) {
                for (int n; (n = input.read(block)) != -1;) out.write(block, 0, n);
            }
            int status = c.getResponseCode();
            if (status != 201) throw new Rejected(failure(status));
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream result = new ByteArrayOutputStream();
                for (int n; (n = in.read(block)) != -1;) {
                    if (result.size() + n > 8192) throw new IOException("报告回执过长");
                    result.write(block, 0, n);
                }
                JSONObject receipt = new JSONObject(result.toString("UTF-8"));
                String id = receipt.getString("reportId");
                if (!UUID.fromString(id).toString().equalsIgnoreCase(id)) throw new IOException("无效报告编号");
                String expiry = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                        .withZone(ZoneId.systemDefault()).format(Instant.parse(receipt.getString("expiresAt")));
                return "已上传 · 编号 " + id + "\n服务器保存至 " + expiry + "（本地时间）";
            } catch (JSONException | IllegalArgumentException | java.time.DateTimeException invalid) {
                throw new IOException("无法确认日志上传回执");
            }
        } finally {
            c.disconnect();
        }
    }

    private static String failure(int status) {
        String reason;
        switch (status) {
            case 400: case 415: reason = "服务器不接受此日志格式"; break;
            case 403: reason = "服务器未允许当前安装包上报"; break;
            case 404: reason = "当前服务器未启用日志上报"; break;
            case 413: reason = "日志超过服务器大小限制"; break;
            case 429: reason = "上报过于频繁，请稍后手动重试"; break;
            default: reason = "未收到有效回执，请检查服务器设置";
        }
        return "上传失败（HTTP " + status + "）" + reason;
    }
}
