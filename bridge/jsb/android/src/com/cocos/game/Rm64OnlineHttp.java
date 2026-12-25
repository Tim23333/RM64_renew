package com.cocos.game;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.IDN;
import java.net.InetAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.Map;
import java.util.TimeZone;

/** Blocking B09 wire adapter. The controller owns threads, credentials, epochs and refresh decisions. */
final class Rm64OnlineHttp {
    static final String PROFILE = "android-classic-client-v1";
    static final String JUDGEMENT = "native-default";
    private static final String PRODUCTION = "https://www.tim321346659.cn";
    private static final String DEBUG = "http://127.0.0.1:18762";
    private static final String SONGS = "/api/v1/catalog/songs";
    private static final int MAX_JSON = 16 * 1024 * 1024;
    private final String origin;
    private Meta verified;

    static final class Failure extends IOException {
        private static final long serialVersionUID = 1L;
        final int status;
        final String code;

        Failure(int status, String code) {
            // Never retain a response body, URL query, password or token in an exception.
            super(code);
            this.status = status;
            this.code = code;
        }
    }

    static final class Meta {
        final String serverId;
        final boolean catalog;
        final boolean rank;
        final boolean results;
        final boolean tags;
        final boolean rating;
        final boolean favorites;
        final JSONArray slots;
        final ScorePolicy scorePolicy;
        private final Set<String> slotKeys;
        private final Set<String> capabilities;
        boolean supportsPk() { return capabilities.contains(Rm64PkRead.CAPABILITY); }

        private final boolean mediaLeases;
        private final long serverTime;
        private final long receivedNanos = System.nanoTime();

        private Meta(String serverId, boolean catalog, boolean rank, Set<String> slots, Set<String> capabilities,
                JSONArray declaredSlots, boolean mediaLeases, long serverTime, ScorePolicy scorePolicy) {
            this.serverId = serverId;
            this.catalog = catalog;
            this.rank = rank;
            this.results = capabilities.contains("play-results");
            this.slotKeys = slots;
            this.capabilities = capabilities;
            this.slots = declaredSlots;
            this.tags = capabilities.contains("catalog.song-tags");
            this.rating = capabilities.contains("catalog.rating-filter");
            this.favorites = catalog && capabilities.contains("catalog.resolve");
            this.mediaLeases = mediaLeases;
            this.serverTime = serverTime;
            this.scorePolicy = scorePolicy;
        }
    }

    /** Policy permission only, never installed-product/role-level/score admission evidence. */
    static final class ScorePolicy {
        final long policyRevision;
        final boolean valid;
        final String verification;
        final Set<String> scoringProfiles, acceptedDifficulties, deniedRoleKeys;
        final Set<Integer> deniedNativeRoleIds;
        private final boolean enabled;
        private ScorePolicy(long revision, boolean valid, boolean enabled, Set<String> profiles,
                Set<String> difficulties, Set<String> deniedKeys, Set<Integer> deniedIds) {
            policyRevision = revision; this.valid = valid; this.enabled = enabled;
            verification = valid ? "client-reported" : "";
            scoringProfiles = Collections.unmodifiableSet(new HashSet<>(profiles));
            acceptedDifficulties = Collections.unmodifiableSet(new HashSet<>(difficulties));
            deniedRoleKeys = Collections.unmodifiableSet(new HashSet<>(deniedKeys));
            deniedNativeRoleIds = Collections.unmodifiableSet(new HashSet<>(deniedIds));
        }
        boolean permits(int roleId, String difficulty, String profile, String judgement) {
            return valid && enabled && roleId >= 0 && roleId <= 65535 && roleId != 1017
                    && !deniedNativeRoleIds.contains(roleId) && acceptedDifficulties.contains(difficulty)
                    && PROFILE.equals(profile) && scoringProfiles.contains(profile) && JUDGEMENT.equals(judgement);
        }
        private static ScorePolicy disabled() {
            return new ScorePolicy(0, false, false, Collections.emptySet(), Collections.emptySet(),
                    Collections.singleton("dream_girl"), Collections.singleton(1017));
        }
        private static ScorePolicy parse(Object raw, Set<String> capabilities) {
            if (!(raw instanceof JSONObject)) return disabled();
            try {
                JSONObject policy = (JSONObject) raw;
                long revision = policyNumber(policy, "policyRevision", 1, Long.MAX_VALUE);
                if (!"client-reported".equals(text(policy, "verification"))) return disabled();
                Set<String> profiles = policyStrings(policy.getJSONArray("scoringProfiles"), 64);
                Set<String> difficulties = policyStrings(policy.getJSONArray("acceptedDifficulties"), 5);
                if (difficulties.isEmpty()) return disabled();
                for (String difficulty : difficulties) if (!difficulty.matches("ez|nm|hd|mx|sp")) return disabled();
                if (!capabilities.contains("play-results.extended-difficulties")) {
                    difficulties.remove("mx"); difficulties.remove("sp");
                }
                JSONArray denied = policy.getJSONArray("deniedRoles");
                if (denied.length() > 64) return disabled();
                Set<String> seen = new HashSet<>(), deniedKeys = new HashSet<>();
                Set<Integer> deniedIds = new HashSet<>(); deniedKeys.add("dream_girl"); deniedIds.add(1017);
                for (int i = 0; i < denied.length(); i++) {
                    JSONObject role = denied.getJSONObject(i);
                    String key = text(role, "roleKey");
                    if (!key.matches("[a-z][a-z0-9_]{0,39}") || !seen.add(key)) return disabled();
                    JSONObject ids = role.getJSONObject("nativeRoleIds");
                    deniedIds.add((int) policyNumber(ids, "android", 0, 65535)); policyNumber(ids, "ios", 0, 65535);
                    deniedKeys.add(key);
                }
                return new ScorePolicy(revision, true, capabilities.contains("play-results"),
                        profiles, difficulties, deniedKeys, deniedIds);
            } catch (IOException | JSONException invalid) {
                // Existing ARM32 contract: malformed optional score policy disables uploading,
                // while auth/catalog/download remain usable. Never default to upload permission.
                return disabled();
            }
        }
        private static Set<String> policyStrings(JSONArray values, int max) throws IOException, JSONException {
            if (values.length() > max) throw bad("invalid_score_policy");
            Set<String> result = new HashSet<>();
            for (int i = 0; i < values.length(); i++) {
                Object value = values.get(i);
                if (!(value instanceof String) || !((String) value).matches("[a-z][a-z0-9._-]{0,63}")
                        || !result.add((String) value)) throw bad("invalid_score_policy");
            }
            return result;
        }
        private static long policyNumber(JSONObject object, String key, long min, long max) throws IOException, JSONException {
            Object value = object.get(key);
            if (!(value instanceof Integer || value instanceof Long || value instanceof BigInteger))
                throw bad("invalid_score_policy");
            return number(object, key, min, max);
        }
    }

    Rm64OnlineHttp(String origin) {
        if (DEBUG.equals(origin)) {
            this.origin = origin;
        } else if (origin != null && origin.regionMatches(true, 0, "https://", 0, 8)) {
            this.origin = endpoint(origin, 443).origin;
        } else {
            throw new IllegalArgumentException("unsupported_online_origin");
        }
    }

    static final class Endpoint {
        final String host, origin;
        final int port;
        Endpoint(String host, int port, String origin) {
            this.host = host; this.port = port; this.origin = origin;
        }
    }

    /** Parse an explicit HTTPS authority without resolving DNS. The only cleartext transport
     * remains the exact DEBUG constructor exception; it cannot be selected through this edit. */
    static Endpoint endpoint(String address, int port) {
        if (address == null || port < 1 || port > 65535) throw new IllegalArgumentException("invalid_endpoint");
        String input = address.trim();
        if (input.isEmpty()) throw new IllegalArgumentException("invalid_endpoint");
        String absolute = input.regionMatches(true, 0, "https://", 0, 8) ? input : "https://" + input;
        try {
            URI uri = new URI(absolute);
            String authority = uri.getRawAuthority();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || authority == null
                    || authority.isEmpty() || uri.getRawUserInfo() != null
                    || !uri.getRawPath().isEmpty() || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || authority.indexOf('@') >= 0 || authority.indexOf('%') >= 0 || authority.indexOf('\\') >= 0)
                throw new IllegalArgumentException("invalid_endpoint");
            String host, suffix;
            boolean ipv6 = authority.startsWith("[");
            if (ipv6) {
                int end = authority.indexOf(']');
                if (end < 0 || uri.getHost() == null) throw new IllegalArgumentException("invalid_endpoint");
                host = authority.substring(1, end); suffix = authority.substring(end + 1);
                if (!host.matches("[0-9a-fA-F:.]+")) throw new IllegalArgumentException("invalid_endpoint");
                // URI already validated this as a bracketed IPv6 literal. getByName parses
                // only that numeric literal here; no domain name is ever passed to it.
                host = InetAddress.getByName(host).getHostAddress().toLowerCase(Locale.ROOT);
                ipv6 = host.indexOf(':') >= 0;
            } else {
                int colon = authority.indexOf(':');
                host = colon < 0 ? authority : authority.substring(0, colon);
                suffix = colon < 0 ? "" : authority.substring(colon);
                host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
                if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
                if (host.isEmpty() || host.length() > 253) throw new IllegalArgumentException("invalid_endpoint");
                for (String label : host.split("\\.", -1)) {
                    if (label.isEmpty() || label.length() > 63 || !label.matches("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"))
                        throw new IllegalArgumentException("invalid_endpoint");
                }
                if (host.matches("[0-9.]+")) {
                    String[] octets = host.split("\\.");
                    if (octets.length != 4) throw new IllegalArgumentException("invalid_endpoint");
                    for (String octet : octets) {
                        if (octet.length() > 3 || (octet.length() > 1 && octet.startsWith("0"))
                                || Integer.parseInt(octet) > 255) throw new IllegalArgumentException("invalid_endpoint");
                    }
                }
            }
            if (!suffix.isEmpty()) {
                if (!suffix.matches(":[0-9]{1,5}")) throw new IllegalArgumentException("invalid_endpoint");
                int embedded = Integer.parseInt(suffix.substring(1));
                if (embedded < 1 || embedded > 65535 || (port != 443 && port != embedded))
                    throw new IllegalArgumentException("invalid_endpoint");
                port = embedded;
            }
            String canonical = "https://" + (ipv6 ? "[" + host + "]" : host) + (port == 443 ? "" : ":" + port);
            return new Endpoint(host, port, canonical);
        } catch (URISyntaxException | IOException e) {
            throw new IllegalArgumentException("invalid_endpoint");
        }
    }

    Meta meta() throws IOException, JSONException {
        JSONObject d = call("GET", "/api/v1/meta", null, null);
        String id = uuid(d, "serverId");
        if (verified != null && !verified.serverId.equals(id)) throw bad("server_identity_changed");
        if (number(d, "protocolVersion", 1, 1) != 1) throw bad("unsupported_protocol");
        JSONArray versions = d.getJSONArray("supportedProtocolVersions");
        boolean v1 = false;
        for (int i = 0; i < versions.length(); i++) if ("1".equals(versions.get(i).toString())) v1 = true;
        if (!v1) throw bad("unsupported_protocol");
        Set<String> caps = new HashSet<>();
        JSONArray raw = d.getJSONArray("capabilities");
        for (int i = 0; i < raw.length(); i++) {
            Object cap = raw.get(i);
            if (!(cap instanceof String) || ((String) cap).isEmpty() || !caps.add((String) cap)) {
                throw bad("invalid_meta");
            }
        }
        for (String required : new String[]{"auth.enter", "auth.refresh", "auth.logout", "me",
                "auth.enter.v2", "auth.refresh.v2"}) {
            if (!caps.contains(required)) throw bad("auth_v2_required");
        }
        JSONObject policy = d.getJSONObject("authV2");
        number(policy, "authProtocolVersion", 2, 2);
        number(policy, "protocolVersion", 1, 1);
        if (!bool(policy, "requireHttps") || bool(policy, "allowInsecureTls")
                || !bool(policy, "qqRequiredForV2")
                || !"client-reported".equals(text(policy, "identityVerification"))
                || !origin.equals(text(policy, "gameOrigin"))) throw bad("invalid_auth_policy");
        for (String key : new String[]{"identityMode", "qqMode"}) {
            String mode = text(policy, key);
            if (!mode.equals("disabled") && !mode.equals("observe") && !mode.equals("required")) {
                throw bad("invalid_auth_policy");
            }
        }
        String channel = text(policy, "channel"), media = text(policy, "mediaMode");
        if ((!channel.equals("production") && !channel.equals("development"))
                || (!media.equals("legacy") && !media.equals("required"))) throw bad("invalid_auth_policy");
        number(policy, "policyRevision", 1, Long.MAX_VALUE);
        for (String endpoint : new String[]{"ip", "enter", "refresh", "me"}) {
            if (!("/api/v2/auth/" + endpoint).equals(text(policy, endpoint + "Url"))) {
                throw bad("invalid_auth_policy");
            }
        }
        if (!"/api/v2/media/leases".equals(text(policy, "mediaLeaseUrl"))) throw bad("invalid_auth_policy");
        Set<String> slots = new HashSet<>();
        JSONArray supportedSlots = new JSONArray();
        JSONArray declared = d.getJSONObject("catalog").getJSONArray("slots");
        for (int i = 0; i < declared.length(); i++) {
            JSONObject slot = declared.getJSONObject(i);
            long keys = number(slot, "keys", 4, 6);
            String difficulty = text(slot, "difficulty");
            if (!difficulty.matches("ez|nm|hd|mx|sp")) continue;
            if (difficulty.matches("mx|sp") && !caps.contains("catalog.classic.extended-difficulties")) continue;
            if (!slots.add(keys + ":" + difficulty)) throw bad("invalid_meta");
            supportedSlots.put(new JSONObject().put("keys", keys).put("difficulty", difficulty));
        }
        verified = new Meta(id, caps.contains("catalog.query") && !slots.isEmpty(),
                caps.contains("leaderboards"), slots, caps, supportedSlots, media.equals("required"), timestamp(text(d, "serverTime")),
                ScorePolicy.parse(d.opt("scorePolicy"), caps));
        return verified;
    }

    JSONObject enter(String username, String password, String qq, String installationId, JSONObject installed)
            throws IOException, JSONException {
        return enter(username, password, qq, installationId, installed, () -> true);
    }

    JSONObject enter(String username, String password, String qq, String installationId, JSONObject installed,
            java.util.function.BooleanSupplier stillSelected) throws IOException, JSONException {
        JSONObject body = authBody(installationId, installed).put("username", username)
                .put("password", password).put("qqNumber", qq);
        if (!stillSelected.getAsBoolean()) throw bad("request_cancelled");
        JSONObject result = session(call("POST", "/api/v2/auth/enter", body, null), body);
        if (!qq.equals(text(result.getJSONObject("qqBinding"), "qqNumber"))) throw bad("invalid_session");
        String action = text(result, "accountAction");
        if (!action.equals("registered") && !action.equals("bound_existing") && !action.equals("logged_in")) {
            throw bad("invalid_session");
        }
        if (bool(result, "created") != action.equals("registered")) throw bad("invalid_session");
        return result;
    }

    JSONObject refresh(String refreshToken, String installationId, JSONObject installed)
            throws IOException, JSONException {
        token(refreshToken);
        JSONObject body = authBody(installationId, installed).put("refreshToken", refreshToken);
        JSONObject result = session(call("POST", "/api/v2/auth/refresh", body, null), body);
        if (refreshToken.equals(text(result, "refreshToken"))) throw bad("invalid_session");
        return result;
    }

    void logout(String access) throws IOException, JSONException {
        ensureMeta();
        bool(call("POST", "/api/v1/auth/logout", null, token(access)), "revoked");
    }

    private JSONObject authBody(String installationId, JSONObject installed) throws IOException, JSONException {
        ensureMeta();
        JSONObject body = new JSONObject().put("authProtocolVersion", 2).put("protocolVersion", 1)
                .put("platform", "android").put("installationId", installationId);
        for (String key : new String[]{"packageName", "clientVersion", "signingCertSha256"}) {
            body.put(key, text(installed, key));
        }
        body.put("clientVersionCode", number(installed, "clientVersionCode", 1, Long.MAX_VALUE));
        // As in the Android v2 client, a missing observation is explicitly null.
        // Never retry the credential POST or ignore a TLS, identity or admission failure.
        JSONObject ip;
        try {
            ip = call("GET", "/api/v2/auth/ip", null, null);
        } catch (Failure failure) {
            switch (failure.status) {
                case 404: case 408: case 500: case 502: case 503: case 504:
                    return body.put("clientReportedIp", JSONObject.NULL);
                default: throw failure;
            }
        } catch (java.net.SocketTimeoutException | java.net.SocketException | java.io.EOFException unavailable) {
            return body.put("clientReportedIp", JSONObject.NULL);
        }
        if (!verified.serverId.equals(uuid(ip, "serverId"))) throw bad("server_identity_changed");
        String source = text(ip, "observedIpSource");
        if (!source.equals("peer") && !source.equals("proxy") && !source.equals("edgeone")) throw bad("invalid_ip_response");
        body.put("clientReportedIp", text(ip, "observedIp"));
        return body;
    }

    private JSONObject session(JSONObject d, JSONObject body) throws IOException, JSONException {
        if (!verified.serverId.equals(uuid(d, "serverId"))) throw bad("server_identity_changed");
        uuid(d, "sessionId");
        uuid(d.getJSONObject("user"), "id");
        text(d.getJSONObject("user"), "username");
        text(d.getJSONObject("user"), "displayName");
        token(text(d, "accessToken"));
        token(text(d, "refreshToken"));
        long accessExpiry = timestamp(text(d, "accessExpiresAt"));
        if (accessExpiry <= 0 || timestamp(text(d, "refreshExpiresAt")) < accessExpiry) throw bad("invalid_session");
        if (!"Bearer".equals(text(d, "tokenType"))) throw bad("invalid_session");
        number(d, "authProtocolVersion", 2, 2);
        JSONObject identity = d.getJSONObject("clientIdentity");
        for (String key : new String[]{"packageName", "clientVersion", "signingCertSha256"}) {
            if (!text(body, key).equals(text(identity, key))) throw bad("invalid_session");
        }
        if (number(body, "clientVersionCode", 1, Long.MAX_VALUE)
                != number(identity, "clientVersionCode", 1, Long.MAX_VALUE)
                || !"client-reported".equals(text(identity, "verification"))
                || !body.get("clientReportedIp").equals(d.get("clientReportedIp"))) throw bad("invalid_session");
        JSONObject binding = d.getJSONObject("qqBinding");
        String method = text(binding, "verificationMethod");
        if (!"bound".equals(text(binding, "status")) || !text(binding, "qqNumber").matches("[1-9][0-9]{4,19}")
                || (!method.equals("self_declared") && !method.equals("admin_set"))) throw bad("invalid_session");
        return d;
    }

    Rm64OnlinePlayManifest manifest(String access, Rm64OnlinePlayManifest.Selection expected,
            Meta meta, CoverTransfer transfer) throws IOException, JSONException {
        if (meta == null || meta != verified) throw bad("meta_required");
        if (expected == null || !meta.serverId.equals(expected.serverId)) throw bad("play_identity_mismatch");
        if (transfer == null) throw bad("invalid_play_transfer");
        transfer.check();
        if (!meta.capabilities.contains("downloads") || !meta.capabilities.contains("downloads.content-sha256"))
            throw bad("unsupported_download_integrity");
        if (!meta.slotKeys.contains(expected.keys + ":" + expected.difficulty)
                || ((expected.difficulty.equals("mx") || expected.difficulty.equals("sp"))
                    && !meta.capabilities.contains("catalog.classic.extended-difficulties"))) throw bad("unsupported_slot");
        String path = "/api/v1/songs/" + expected.songId + "/versions/" + expected.songVersionId
                + "/download-manifest?chartId=" + expected.chartId + "&keys=" + expected.keys
                + "&difficulty=" + encode(expected.difficulty);
        JSONObject response = call("GET", path, null, token(access), transfer);
        Rm64OnlinePlayManifest result = Rm64OnlinePlayManifest.parse(origin, expected, response);
        transfer.check();
        return result;
    }

    /** Full transfer only. Never opens a cache file, closes or flushes the injected output.
     * Any exception requires the caller to discard staging output. No automatic retry. */
    Rm64OnlinePlayManifest.Downloaded download(String access, Rm64OnlinePlayManifest manifest,
            Rm64OnlinePlayManifest.Asset asset, Meta meta, OutputStream output, CoverTransfer transfer)
            throws IOException, JSONException {
        if (meta == null || meta != verified) throw bad("meta_required");
        if (manifest == null || !origin.equals(manifest.origin)
                || !meta.serverId.equals(manifest.selection.serverId) || !manifest.owns(asset))
            throw bad("play_identity_mismatch");
        if (output == null || transfer == null) throw bad("invalid_play_transfer");
        transfer.check();
        String credential = token(access);
        // ARM32/current server contract: IMD uses access; only media uses a media lease.
        if (meta.mediaLeases && !asset.kind.equals("chart"))
            credential = playLease(credential, asset, meta, transfer);
        transfer.check();
        HttpURLConnection connection = (HttpURLConnection) new URL(origin + asset.url).openConnection(Proxy.NO_PROXY);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10000); connection.setReadTimeout(15000); connection.setUseCaches(false);
        connection.setRequestProperty("Accept", asset.mediaType);
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Authorization", "Bearer " + credential);
        try {
            transfer.bind(connection);
            int status = connection.getResponseCode();
            if (status != 200) throw playAssetFailure(connection, status, meta, transfer);
            String type = connection.getContentType(), length = connection.getHeaderField("Content-Length");
            String encoding = connection.getHeaderField("Content-Encoding");
            if (!asset.mediaType.equalsIgnoreCase(type) || !("\"" + asset.sha256 + "\"").equals(connection.getHeaderField("ETag"))
                    || connection.getHeaderField("Content-Range") != null || connection.getHeaderField("Transfer-Encoding") != null
                    || (encoding != null && !encoding.equalsIgnoreCase("identity"))) throw bad("invalid_play_asset_headers");
            if (length == null || !length.matches("[0-9]{1,12}") || Long.parseLong(length) != asset.bytes)
                throw bad("invalid_play_asset_length");
            try (InputStream input = connection.getInputStream()) {
                return streamPlayAsset(manifest, asset, input, output, transfer);
            }
        } catch (IOException error) {
            transfer.check();
            throw error;
        } finally { transfer.unbind(connection); connection.disconnect(); }
    }

    private String playLease(String access, Rm64OnlinePlayManifest.Asset asset, Meta meta, CoverTransfer transfer)
            throws IOException, JSONException {
        JSONObject lease = call("POST", "/api/v2/media/leases",
                new JSONObject().put("assetIds", new JSONArray().put(asset.assetId)), access, transfer);
        if (!meta.serverId.equals(uuid(lease, "serverId")) || !"Bearer".equals(text(lease, "tokenType"))
                || !"game.download".equals(text(lease, "scope"))) throw bad("invalid_media_lease");
        uuid(lease, "leaseId");
        long now = meta.serverTime + Math.max(0, (System.nanoTime() - meta.receivedNanos) / 1000000L);
        if (timestamp(text(lease, "expiresAt")) <= now) throw bad("invalid_media_lease");
        JSONArray assets = lease.getJSONArray("assets");
        if (assets.length() != 1 || !asset.assetId.equals(uuid(assets.getJSONObject(0), "assetId"))
                || !asset.url.equals(text(assets.getJSONObject(0), "url"))) throw bad("invalid_media_lease");
        transfer.check();
        return token(text(lease, "leaseToken"));
    }

    private static Rm64OnlinePlayManifest.Downloaded streamPlayAsset(Rm64OnlinePlayManifest manifest,
            Rm64OnlinePlayManifest.Asset asset, InputStream input, OutputStream output, CoverTransfer transfer)
            throws IOException {
        MessageDigest digest = Rm64OnlinePlayManifest.sha256();
        Rm64OnlinePlayManifest.FormatCheck format = new Rm64OnlinePlayManifest.FormatCheck(asset, manifest.selection.keys);
        byte[] buffer = new byte[65536];
        long total = 0;
        while (true) {
            transfer.check();
            int count;
            try { count = input.read(buffer); }
            catch (IOException e) { transfer.check(); throw bad("download_interrupted"); }
            if (count == -1) break;
            transfer.check();
            if (count > asset.bytes - total) throw bad("invalid_play_asset_length");
            format.update(buffer, 0, count);
            digest.update(buffer, 0, count);
            transfer.check();
            try { output.write(buffer, 0, count); }
            catch (IOException e) { transfer.check(); throw bad("download_output_failed"); }
            total += count;
        }
        if (total != asset.bytes) throw bad("invalid_play_asset_length");
        String actual = Rm64OnlinePlayManifest.hex(digest.digest());
        if (!asset.sha256.equals(actual)) throw bad("invalid_play_integrity");
        format.finish(); transfer.check();
        return manifest.downloaded(asset, total, actual);
    }

    private Failure playAssetFailure(HttpURLConnection connection, int status, Meta meta, CoverTransfer transfer)
            throws IOException {
        if (status >= 300 && status < 400) return new Failure(status, "redirect_rejected");
        String type = connection.getContentType();
        if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/json"))
            return new Failure(status, "asset_http_failed");
        InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        if (stream == null) return new Failure(status, "asset_http_failed");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream input = stream) {
            byte[] block = new byte[4096];
            for (int count; (count = input.read(block)) != -1;) {
                transfer.check();
                if (bytes.size() + count > 65536) return new Failure(status, "invalid_error_response");
                bytes.write(block, 0, count);
            }
        }
        try {
            JSONObject body = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            if (body.has("serverId") && !meta.serverId.equals(uuid(body, "serverId"))) return bad("server_identity_changed");
            String code = text(body.getJSONObject("error"), "code");
            return new Failure(status, code.matches("[a-z][a-z0-9_]{0,95}") ? code : "invalid_error_response");
        } catch (JSONException invalid) { return new Failure(status, "invalid_error_response"); }
    }

    JSONObject pk(String op, JSONObject request, String access, Meta meta, String user) throws IOException, JSONException {
        if (meta == null || meta != verified) throw bad("meta_required");
        if (!meta.supportsPk()) throw bad("unsupported_capability");
        token(access);
        return Rm64PkRead.fetch(op, request, meta.serverId, user, path -> call("GET", path, null, access));
    }

    JSONObject pkCall(String method, String path, JSONObject body, String access, Meta meta) throws IOException, JSONException {
        return pkBytes(method, path, body == null ? null : body.toString(), access, meta);
    }

    JSONObject pkBytes(String method, String path, String body, String access, Meta meta) throws IOException, JSONException {
        if (meta == null || meta != verified) throw bad("meta_required");
        if (!meta.supportsPk()) throw bad("unsupported_capability");
        final String id = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
        final String queue = "/api/v2/pk/queue";
        final String match = "/api/v2/pk/matches/" + id;
        final String economy = "/api/v2/pk/economy";
        final boolean permitted;
        switch (method) {
        case "GET":
            permitted = body == null && (path.equals("/api/v2/pk/rooms") || path.equals(queue)
                    || path.matches(queue + "/" + id) || path.matches(match + "(?:[?]statisticsVersion=2|/progress)")
                    || path.matches(economy + "[?]installationId=" + id + "&walletInstanceId=" + id));
            break;
        case "POST":
            permitted = body != null && (path.equals(queue) || path.equals("/api/v2/pk/startup")
                    || path.matches(economy + "/" + id + "/ack") || path.matches(match
                        + "/(?:ready|start|entered|loadout-finalize|music-started|cancel|results-with-statistics|over|progress[?]includeLatest=1)"));
            break;
        case "DELETE": permitted = body != null && path.equals(queue); break;
        default: permitted = false;
        }
        if (!permitted) throw bad("invalid_pk_dispatch");
        final byte[] bytes = body == null ? null : body.getBytes(StandardCharsets.UTF_8);
        if (bytes != null && bytes.length > 65536) throw bad("invalid_pk_dispatch");
        return call(method, path, token(access), bytes, null, method.equals("POST") && path.equals(queue));
    }

    JSONObject browse(String op, JSONObject request, String access, Meta meta, Map<String, CoverRef> covers)
            throws IOException, JSONException {
        if (meta == null || meta != verified) throw bad("meta_required");
        token(access);
        if (op.equals("rank")) return rank(request, access, meta);
        if (op.equals("tags")) return tags(access, meta);
        if (!op.equals("catalog") && !op.equals("detail")) throw bad("unsupported_operation");
        int keys = (int) number(request, "keys", 4, 6);
        String difficulty = text(request, "difficulty");
        if (!meta.catalog) throw bad("unsupported_capability");
        if (!meta.slotKeys.contains(keys + ":" + difficulty)) throw bad("unsupported_slot");
        boolean page = op.equals("catalog");
        JSONObject echoedQuery = new JSONObject().put("keys", keys).put("difficulty", difficulty);
        JSONArray selectedTags = new JSONArray();
        boolean favorites = false;
        String path = SONGS + (page ? "" : "/" + uuid(request, "songId"));
        String query = "?keys=" + keys + "&difficulty=" + encode(difficulty);
        JSONObject resolve = null;
        if (page) {
            echoedQuery.put("q", text(request, "q").trim());
            query += "&q=" + encode(text(echoedQuery, "q")) + paging(request, 100);
            if (request.has("expectedRevision")) query += "&expectedRevision=" + decimal(request, "expectedRevision");
            for (String key : new String[]{"ratingMin", "ratingMax"}) {
                if (!request.isNull(key)) {
                    if (!meta.capabilities.contains("catalog.rating-filter")) throw bad("unsupported_capability");
                    long rating = number(request, key, 0, 65535);
                    echoedQuery.put(key, rating);
                    query += "&" + key + "=" + rating;
                }
            }
            if (echoedQuery.has("ratingMin") && echoedQuery.has("ratingMax")
                    && echoedQuery.getLong("ratingMin") > echoedQuery.getLong("ratingMax")) throw bad("invalid_rating_range");
            if (request.has("tagIds")) {
                selectedTags = tagIds(request.getJSONArray("tagIds"));
                if (selectedTags.length() > 0 && !meta.tags) throw bad("unsupported_capability");
                echoedQuery.put("tagIds", selectedTags);
            }
            if (meta.tags) {
                query += "&matchMode=all";
                for (int i = 0; i < selectedTags.length(); i++) query += "&tagIds=" + encode(selectedTags.getString(i));
            }
            if (request.has("category")) {
                if (!"favorites".equals(text(request, "category"))) throw bad("unsupported_category");
                if (!meta.favorites) throw bad("unsupported_capability");
                favorites = true;
                echoedQuery.put("category", "favorites");
                JSONArray ids = request.getJSONArray("favoriteSongIds");
                if (ids.length() > 5000) throw bad("favorites_limit");
                for (int i = 0; i < ids.length(); i++) uuid(new JSONObject().put("id", ids.get(i)), "id");
                resolve = new JSONObject(echoedQuery.toString());
                resolve.remove("category");
                resolve.put("songIds", ids).put("offset", number(request, "offset", 0, Integer.MAX_VALUE - 100))
                        .put("limit", number(request, "limit", 1, 100));
                if (meta.tags) resolve.put("tagIds", selectedTags).put("matchMode", "all");
                if (request.has("expectedRevision")) resolve.put("expectedRevision", new BigInteger(decimal(request, "expectedRevision")));
            }
        } else {
            query += "&expectedRevision=" + decimal(request, "catalogRevision");
        }
        JSONObject d = favorites ? call("POST", SONGS + "/resolve", resolve, access) : call("GET", path + query, null, access);
        if (!meta.serverId.equals(uuid(d, "serverId"))) throw bad("server_identity_changed");
        number(d, "schema", 1, 1);
        if (number(d, "keys", 4, 6) != keys || !difficulty.equals(text(d, "difficulty"))) throw bad("invalid_catalog_slot");
        JSONObject out = new JSONObject().put("catalogRevision", decimal(d, "revision"));
        if (page) {
            JSONArray items = d.getJSONArray("items"), projected = new JSONArray();
            validatePage(d, request, items);
            if (!text(request, "q").trim().equals(text(d, "q"))) throw bad("invalid_catalog_query");
            if (meta.tags && (!"all".equals(text(d, "matchMode"))
                    || !selectedTags.toString().equals(tagIds(d.getJSONArray("tagIds")).toString()))) throw bad("invalid_catalog_tags");
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i), song = song(item);
                if (!ids.add(text(song, "songId"))) throw bad("duplicate_song");
                JSONArray charts = charts(item, keys, difficulty);
                for (int j = 0; j < charts.length(); j++) {
                    JSONObject chart = charts.getJSONObject(j);
                    if (echoedQuery.has("ratingMin") && number(chart, "rating", 0, 65535) < echoedQuery.getLong("ratingMin")
                            || echoedQuery.has("ratingMax") && number(chart, "rating", 0, 65535) > echoedQuery.getLong("ratingMax")) throw bad("invalid_catalog_rating");
                }
                if (favorites) {
                    boolean member = false;
                    JSONArray favoriteIds = request.getJSONArray("favoriteSongIds");
                    for (int j = 0; j < favoriteIds.length(); j++) if (text(song, "songId").equals(favoriteIds.getString(j))) member = true;
                    if (!member) throw bad("invalid_favorites_result");
                }
                song.put("selection", choose(item, charts));
                cover(item, song, meta, covers);
                projected.put(song);
            }
            boolean more = bool(d, "hasMore");
            if (more != (number(d, "offset", 0, Integer.MAX_VALUE) + items.length()
                    < number(d, "total", 0, Integer.MAX_VALUE))) throw bad("invalid_page");
            out.put("query", echoedQuery)
                    .put("hasMore", more).put("items", projected);
            copyPage(d, out);
        } else {
            JSONObject item = d.getJSONObject("item"), song = song(item);
            if (!text(request, "songId").equals(text(song, "songId"))) throw bad("song_identity_changed");
            JSONArray charts = charts(item, keys, difficulty);
            JSONObject selected = request.getJSONObject("selection"), found = null;
            for (int i = 0; i < charts.length(); i++) {
                JSONObject chart = charts.getJSONObject(i);
                if (sameChart(chart, selected)) found = chart;
            }
            // The route sees the new revision first and restarts at offset zero. Do not hide that
            // signal behind an old chart which disappeared in the newly published snapshot.
            if (found == null && !decimal(request, "catalogRevision").equals(decimal(d, "revision"))) {
                found = choose(item, charts);
            }
            if (found == null) throw bad("selected_chart_missing");
            cover(item, song, meta, covers);
            out.put("song", song).put("charts", charts).put("selection", found);
        }
        return out;
    }

    private JSONObject tags(String access, Meta meta) throws IOException, JSONException {
        if (!meta.tags) throw bad("unsupported_capability");
        JSONObject d = call("GET", "/api/v1/catalog/tags", null, access);
        if (!meta.serverId.equals(uuid(d, "serverId"))) throw bad("server_identity_changed");
        number(d, "schema", 1, 1);
        JSONArray raw = d.getJSONArray("items"), items = new JSONArray();
        if (raw.length() > 512) throw bad("invalid_tags");
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject row = raw.getJSONObject(i);
            String id = text(row, "tagId");
            if (!id.matches("[a-z0-9][a-z0-9_-]{0,63}") || !ids.add(id) || !bool(row, "active")) throw bad("invalid_tags");
            items.put(new JSONObject().put("id", id).put("label", text(row, "label")));
        }
        return new JSONObject().put("items", items);
    }

    private static JSONArray tagIds(JSONArray raw) throws IOException, JSONException {
        if (raw.length() > 20) throw bad("invalid_catalog_tags");
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < raw.length(); i++) {
            Object id = raw.get(i);
            if (!(id instanceof String) || !((String) id).matches("[a-z0-9][a-z0-9_-]{0,63}")) throw bad("invalid_catalog_tags");
            ids.add((String) id);
        }
        ArrayList<String> ordered = new ArrayList<>(ids);
        Collections.sort(ordered);
        return new JSONArray(ordered);
    }

    static final class CoverRef {
        final String key;
        private final String serverId, origin, id, hash, type, path;
        private final long size;

        private CoverRef(String serverId, String origin, String id, String hash, String type, String path, long size) {
            this.serverId = serverId; this.origin = origin; this.id = id;
            this.hash = hash; this.type = type; this.path = path; this.size = size;
            key = sha256((serverId + "\n" + id + "\n" + hash).getBytes(StandardCharsets.UTF_8));
        }
    }

    /** One terminal cancellation token per cover job, spanning lease and image connections. */
    static final class CoverTransfer {
        private boolean cancelled;
        private HttpURLConnection connection;

        void cancel() {
            HttpURLConnection active;
            synchronized (this) { cancelled = true; active = connection; }
            if (active != null) active.disconnect();
        }
        private synchronized void check() throws Failure {
            if (cancelled) throw bad("request_cancelled");
        }
        private synchronized void bind(HttpURLConnection active) throws Failure {
            check();
            if (connection != null) throw bad("cover_transfer_busy");
            connection = active;
        }
        private synchronized void unbind(HttpURLConnection active) {
            if (connection == active) connection = null;
        }
    }

    private void cover(JSONObject item, JSONObject song, Meta meta, Map<String, CoverRef> covers) throws JSONException {
        if (item.isNull("cover")) return;
        // Metadata validation is local. No lease or image HTTP may delay the catalog response.
        try {
            JSONObject descriptor = item.getJSONObject("cover");
            String id = uuid(descriptor, "assetId"), expectedHash = hash(descriptor, "sha256");
            String type = text(descriptor, "mediaType"), target = text(descriptor, "url");
            long size = number(descriptor, "bytes", 1, 8 * 1024 * 1024);
            if (!type.equals("image/png") && !type.equals("image/jpeg") && !type.equals("image/webp"))
                throw bad("invalid_cover_type");
            String path = "/api/v1/assets/" + id;
            if (!path.equals(target)) throw bad("invalid_cover_origin");
            if (!descriptor.isNull("fallbackSource")
                    && (!"server-white-png-v1".equals(text(descriptor, "fallbackSource"))
                        || !"image/png".equals(type) || size != 68
                        || !"36c907715b80d7cdad0e196256966a3353b771387aefb1116d8769dacc81b675".equals(expectedHash)))
                throw bad("invalid_cover_fallback");
            CoverRef ref = new CoverRef(meta.serverId, origin, id, expectedHash, type, path, size);
            song.put("coverKey", ref.key);
            if (covers != null) covers.put(ref.key, ref);
        } catch (IOException | JSONException error) {
            song.put("coverError", error instanceof Failure ? ((Failure) error).code : "invalid_cover");
        }
    }

    String fetchCover(CoverRef ref, String access, Meta meta, File cache, CoverTransfer transfer)
            throws IOException, JSONException {
        try { return fetchCoverCached(ref, access, meta, cache, transfer); }
        catch (Rm64OnlineCoverCache.Failure failure) { throw bad(failure.code); }
    }

    private String fetchCoverCached(CoverRef ref, String access, Meta meta, File cache, CoverTransfer transfer)
            throws IOException, JSONException {
        if (meta == null || meta != verified) throw bad("meta_required");
        if (ref == null || !origin.equals(ref.origin) || !meta.serverId.equals(ref.serverId)) throw bad("invalid_cover_identity");
        token(access);
        transfer.check();
        Rm64OnlineCoverCache disk = new Rm64OnlineCoverCache(cache, ref.key, ref.hash, ref.type, ref.size);
        String cached = disk.find(transfer::check);
        if (cached != null) return cached;
        String credential = access;
        if (meta.mediaLeases) {
            JSONObject lease = call("POST", "/api/v2/media/leases",
                    new JSONObject().put("assetIds", new JSONArray().put(ref.id)), access, transfer);
            if (!meta.serverId.equals(uuid(lease, "serverId")) || !"Bearer".equals(text(lease, "tokenType"))
                    || !"game.download".equals(text(lease, "scope"))) throw bad("invalid_media_lease");
            uuid(lease, "leaseId");
            long now = meta.serverTime + Math.max(0, (System.nanoTime() - meta.receivedNanos) / 1000000L);
            if (timestamp(text(lease, "expiresAt")) <= now) throw bad("invalid_media_lease");
            JSONArray assets = lease.getJSONArray("assets");
            if (assets.length() != 1 || !ref.id.equals(uuid(assets.getJSONObject(0), "assetId"))
                    || !ref.path.equals(text(assets.getJSONObject(0), "url"))) throw bad("invalid_media_lease");
            credential = token(text(lease, "leaseToken"));
        }
        transfer.check();
        HttpURLConnection c = (HttpURLConnection) new URL(origin + ref.path).openConnection(Proxy.NO_PROXY);
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setUseCaches(false);
        c.setRequestProperty("Accept", ref.type);
        c.setRequestProperty("Accept-Encoding", "identity");
        c.setRequestProperty("Authorization", "Bearer " + token(credential));
        byte[] data;
        try {
            transfer.bind(c);
            int status = c.getResponseCode();
            if (status != 200) throw coverFailure(c, status, meta, transfer);
            String mime = c.getContentType();
            if (mime == null || !ref.type.equalsIgnoreCase(mime.split(";", 2)[0].trim())) throw bad("invalid_cover_type");
            long declared = c.getHeaderFieldLong("Content-Length", -1);
            if (declared != -1 && declared != ref.size) throw bad("invalid_cover_length");
            try (InputStream in = c.getInputStream()) { data = Rm64OnlineCoverCache.read(in, ref.size, transfer::check); }
            disk.verify(data);
        } catch (IOException error) {
            transfer.check();
            throw error;
        } finally { transfer.unbind(c); c.disconnect(); }
        return disk.publish(data, transfer::check);
    }

    private Failure coverFailure(HttpURLConnection c, int status, Meta meta, CoverTransfer transfer) throws IOException {
        if (status >= 300 && status < 400) return new Failure(status, "redirect_rejected");
        String type = c.getContentType();
        if (type != null && "application/json".equalsIgnoreCase(type.split(";", 2)[0].trim())) {
            InputStream stream = c.getErrorStream();
            if (stream != null) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream input = stream) {
                    byte[] block = new byte[4096];
                    for (int n; (n = input.read(block)) != -1;) {
                        transfer.check();
                        if (bytes.size() + n > 65536) return new Failure(status, "cover_http_failed");
                        bytes.write(block, 0, n);
                    }
                }
                try {
                    JSONObject body = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                    if (body.has("serverId") && !meta.serverId.equals(uuid(body, "serverId"))) return bad("server_identity_changed");
                    String code = text(body.getJSONObject("error"), "code");
                    if ((status == 404 && code.equals("asset_not_found"))
                            || (status == 401 && (code.equals("access_token_expired") || code.equals("session_relogin_required"))))
                        return new Failure(status, code);
                } catch (JSONException invalid) { return new Failure(status, "cover_http_failed"); }
            }
        }
        return new Failure(status, "cover_http_failed");
    }

    private static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    JSONObject history(JSONObject request, String access, Meta meta, String user) throws IOException, JSONException {
        if (!meta.results) throw bad("unsupported_capability");
        JSONObject page = call("GET", "/api/v1/me/play-results?" + paging(request, 50).substring(1), null, access);
        JSONArray raw = page.getJSONArray("items"), items = new JSONArray();
        validatePage(page, request, raw);
        Set<String> runs = new HashSet<>();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject row = raw.getJSONObject(i);
            String run = uuid(row, "runId"), played = text(row, "playedAt");
            String difficulty = text(row, "difficulty"), outcome = text(row, "outcome");
            if (!user.equals(uuid(row, "userId")) || !runs.add(run) ||
                    !difficulty.matches("ez|nm|hd|mx|sp") || !outcome.matches("completed|failed|quit"))
                throw bad("invalid_history_row");
            timestamp(played);
            items.put(new JSONObject().put("runId", run).put("resultId", uuid(row, "resultId"))
                    .put("songId", uuid(row, "songId")).put("title", text(row, "songTitle"))
                    .put("keys", number(row, "keys", 4, 6)).put("difficulty", difficulty)
                    .put("score", number(row, "score", 0, Integer.MAX_VALUE)).put("outcome", outcome)
                    .put("playedAt", played));
        }
        JSONObject out = new JSONObject().put("items", items);
        copyPage(page, out);
        return out;
    }

    private JSONObject rank(JSONObject request, String access, Meta meta) throws IOException, JSONException {
        if (!meta.rank) throw bad("unsupported_capability");
        JSONObject p = request.getJSONObject("partition");
        String id = uuid(p, "chartId"), revision = hash(p, "chartRevision");
        if (!PROFILE.equals(text(p, "scoringProfile")) || !JUDGEMENT.equals(text(p, "judgementMode"))) throw bad("invalid_partition");
        JSONObject d = call("GET", "/api/v1/leaderboards/charts/" + id + "?chartRevision=" + revision
                + "&scoringProfile=" + PROFILE + "&judgementMode=" + JUDGEMENT + paging(request, 100), null, access);
        if (d.has("serverId") && !meta.serverId.equals(uuid(d, "serverId"))) throw bad("server_identity_changed");
        if (!samePartition(d, p)) throw bad("partition_mismatch");
        JSONArray raw = d.getJSONArray("items"), items = new JSONArray();
        validatePage(d, request, raw);
        Set<String> users = new HashSet<>();
        long offset = number(d, "offset", 0, Integer.MAX_VALUE);
        for (int i = 0; i < raw.length(); i++) {
            JSONObject row = raw.getJSONObject(i);
            if (!samePartition(row, p) || !"completed".equals(text(row, "outcome"))
                    || !users.add(uuid(row, "userId")) || number(row, "rank", 1, Integer.MAX_VALUE) != offset + i + 1) {
                throw bad("invalid_rank_row");
            }
            JSONObject item = new JSONObject().put("rank", offset + i + 1).put("displayName", text(row, "displayName"))
                    .put("score", number(row, "score", 0, Integer.MAX_VALUE));
            if (!row.isNull("roleName")) item.put("roleName", text(row, "roleName"));
            if (!row.isNull("playedAt")) { timestamp(text(row, "playedAt")); item.put("playedAt", text(row, "playedAt")); }
            items.put(item);
        }
        JSONObject out = new JSONObject().put("partition", new JSONObject(p.toString())).put("items", items);
        copyPage(d, out);
        return out;
    }

    private static JSONObject song(JSONObject item) throws IOException, JSONException {
        return new JSONObject().put("songId", uuid(item, "songId")).put("songVersionId", uuid(item, "songVersionId"))
                .put("title", text(item, "title")).put("artist", text(item, "artist"))
                .put("chartCount", item.getJSONArray("charts").length());
    }

    private static JSONArray charts(JSONObject item, int keys, String difficulty) throws IOException, JSONException {
        JSONArray raw = item.getJSONArray("charts"), out = new JSONArray();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject c = raw.getJSONObject(i);
            if (!ids.add(uuid(c, "chartId"))) throw bad("duplicate_chart");
            if (number(c, "keys", 4, 6) != keys || !difficulty.equals(text(c, "difficulty"))
                    || !"classic".equals(text(c, "mode")) || !"imd".equals(text(c, "format"))) throw bad("invalid_chart_slot");
            JSONObject chart = new JSONObject().put("songId", uuid(item, "songId"))
                    .put("songVersionId", uuid(item, "songVersionId")).put("chartId", uuid(c, "chartId"))
                    .put("chartRevision", hash(c, "chartRevision")).put("scoringProfile", PROFILE).put("judgementMode", JUDGEMENT)
                    .put("keys", keys).put("difficulty", difficulty).put("mode", "classic").put("format", "imd");
            for (String key : new String[]{"rating", "durationMs", "noteCount"}) {
                if (!c.isNull(key)) chart.put(key, number(c, key, key.equals("durationMs") ? 1 : 0, Long.MAX_VALUE));
            }
            if (!c.isNull("creator")) chart.put("creator", text(c, "creator"));
            chart.put("isDefault", bool(c, "default"));
            if (!c.isNull("ratingSource")) chart.put("ratingSource", text(c, "ratingSource"));
            out.put(chart);
        }
        if (out.length() == 0) throw bad("catalog_no_charts");
        return out;
    }

    private static JSONObject choose(JSONObject item, JSONArray charts) throws IOException, JSONException {
        JSONArray raw = item.getJSONArray("charts");
        // Preserve server order. First declared default wins; without a default use its first chart.
        for (int i = 0; i < raw.length(); i++) if (bool(raw.getJSONObject(i), "default")) return charts.getJSONObject(i);
        return charts.getJSONObject(0);
    }

    private static boolean samePartition(JSONObject a, JSONObject b) throws IOException, JSONException {
        for (String key : new String[]{"chartId", "chartRevision", "scoringProfile", "judgementMode"}) {
            if (!text(a, key).equals(text(b, key))) return false;
        }
        return true;
    }

    private static boolean sameChart(JSONObject a, JSONObject b) throws IOException, JSONException {
        if (!samePartition(a, b)) return false;
        for (String key : new String[]{"songId", "songVersionId", "difficulty", "mode", "format"}) {
            if (!text(a, key).equals(text(b, key))) return false;
        }
        return number(a, "keys", 4, 6) == number(b, "keys", 4, 6);
    }

    private static String paging(JSONObject request, int max) throws IOException, JSONException {
        return "&offset=" + number(request, "offset", 0, Integer.MAX_VALUE - max)
                + "&limit=" + number(request, "limit", 1, max);
    }

    private static void validatePage(JSONObject d, JSONObject request, JSONArray items) throws IOException, JSONException {
        long total = number(d, "total", 0, Integer.MAX_VALUE), offset = number(d, "offset", 0, Integer.MAX_VALUE);
        long limit = number(d, "limit", 1, 100);
        if (offset != number(request, "offset", 0, Integer.MAX_VALUE) || limit != number(request, "limit", 1, 100)
                || items.length() != Math.min(limit, Math.max(0, total - offset))) throw bad("invalid_page");
    }

    private static void copyPage(JSONObject from, JSONObject to) throws JSONException {
        for (String key : new String[]{"offset", "limit", "total"}) to.put(key, from.get(key));
    }

    private void ensureMeta() throws IOException, JSONException {
        if (verified == null) meta();
    }

    JSONObject result(String access, Rm64OnlineResultOutbox.Dispatch work) throws IOException, JSONException {
        if (verified == null) throw bad("meta_required");
        if (work == null || work.key == null || !verified.serverId.equals(work.key.serverId)
                || work.key.runId == null || !work.key.runId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw bad("invalid_result_dispatch");
        if ("POST".equals(work.method) && "/api/v1/play-results".equals(work.path)) {
            if (work.body == null || work.body.isEmpty()) throw bad("invalid_result_dispatch");
            byte[] bytes = work.body.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > 65536 || !sha256(bytes).equals(work.bodySha256)) throw bad("invalid_result_dispatch");
            return call("POST", work.path, token(access), bytes, null);
        }
        if ("GET".equals(work.method) && ("/api/v1/me/play-results/" + work.key.runId).equals(work.path)
                && "".equals(work.body)) return call("GET", work.path, token(access), (byte[]) null, null);
        throw bad("invalid_result_dispatch");
    }

    private JSONObject call(String method, String path, JSONObject body, String access) throws IOException, JSONException {
        return call(method, path, body, access, null);
    }

    private JSONObject call(String method, String path, JSONObject body, String access, CoverTransfer transfer)
            throws IOException, JSONException {
        return call(method, path, access, body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8), transfer);
    }

    /** Exact frozen request bytes, used by the outbox without JSON reserialization. */
    private JSONObject call(String method, String path, String access, byte[] body, CoverTransfer transfer)
            throws IOException, JSONException {
        return call(method, path, access, body, transfer, false);
    }

    private JSONObject call(String method, String path, String access, byte[] body, CoverTransfer transfer,
            boolean pkStatistics) throws IOException, JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL(origin + path).openConnection(Proxy.NO_PROXY);
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setUseCaches(false);
        c.setRequestMethod(method);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Accept-Encoding", "identity");
        if (pkStatistics) c.setRequestProperty("X-RM-PK-Statistics-Version", "2");
        if (access != null) c.setRequestProperty("Authorization", "Bearer " + token(access));
        try {
            if (transfer != null) transfer.bind(c);
            if (body != null) {
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(body.length);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream out = c.getOutputStream()) { out.write(body); }
            }
            int status = c.getResponseCode();
            if (status >= 300 && status < 400) throw new Failure(status, "redirect_rejected");
            InputStream stream = status >= 400 ? c.getErrorStream() : c.getInputStream();
            if (stream == null) throw new Failure(status, "empty_http_response");
            String contentType = c.getContentType();
            if (contentType == null || !contentType.split(";", 2)[0].trim().equalsIgnoreCase("application/json")) {
                stream.close();
                throw new Failure(status, "invalid_response_type");
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = stream) {
                byte[] block = new byte[8192];
                int n;
                while ((n = in.read(block)) != -1) {
                    if (transfer != null) transfer.check();
                    if (bytes.size() + n > MAX_JSON) throw new Failure(status, "response_too_large");
                    bytes.write(block, 0, n);
                }
            }
            JSONObject result;
            try {
                result = new JSONObject(exactRevisions(new String(bytes.toByteArray(), StandardCharsets.UTF_8)));
            } catch (JSONException invalid) {
                // JSON parser diagnostics can contain the raw authentication response.
                throw new Failure(status, "invalid_json_response");
            }
            if (verified != null && result.has("serverId")
                    && !verified.serverId.equals(uuid(result, "serverId"))) throw bad("server_identity_changed");
            if (status != 200) {
                String code = text(result.getJSONObject("error"), "code");
                if (!code.matches("[a-z][a-z0-9_]{0,95}")) throw new Failure(status, "invalid_error_response");
                throw new Failure(status, code);
            }
            if (transfer != null) transfer.check();
            return result;
        } catch (IOException error) {
            if (transfer != null) transfer.check();
            throw error;
        } finally {
            if (transfer != null) transfer.unbind(c);
            c.disconnect();
        }
    }

    /** Quote only numeric revision tokens before Android JSONTokener can round an unsigned BIGINT.
     * String contents are skipped, including escaped quotes; other wire fields remain untouched. */
    private static String exactRevisions(String json) {
        StringBuilder out = new StringBuilder(json.length());
        for (int i = 0; i < json.length();) {
            if (json.charAt(i) != '"') { out.append(json.charAt(i++)); continue; }
            int start = i++;
            while (i < json.length()) {
                char c = json.charAt(i++);
                if (c == '\\' && i < json.length()) i++;
                else if (c == '"') break;
            }
            String token = json.substring(start, i);
            out.append(token);
            if (!token.equals("\"revision\"")) continue;
            int value = i;
            while (value < json.length() && Character.isWhitespace(json.charAt(value))) value++;
            if (value >= json.length() || json.charAt(value++) != ':') continue;
            while (value < json.length() && Character.isWhitespace(json.charAt(value))) value++;
            int end = value;
            while (end < json.length() && json.charAt(end) >= '0' && json.charAt(end) <= '9') end++;
            if (end == value || end >= json.length() || ",}] \r\n\t".indexOf(json.charAt(end)) < 0) continue;
            out.append(json, i, value).append('"').append(json, value, end).append('"');
            i = end;
        }
        return out.toString();
    }

    private static String text(JSONObject d, String key) throws IOException, JSONException {
        Object value = d.get(key);
        if (!(value instanceof String)) throw bad("invalid_field_" + key);
        return (String) value;
    }

    private static boolean bool(JSONObject d, String key) throws IOException, JSONException {
        Object value = d.get(key);
        if (!(value instanceof Boolean)) throw bad("invalid_field_" + key);
        return (Boolean) value;
    }

    private static String decimal(JSONObject d, String key) throws IOException, JSONException {
        Object value = d.get(key);
        // Android JSONTokener represents in-range integers as Long, including values above 2^53.
        // Reject floating point rather than round a catalog identity through double/getLong coercion.
        if (!(value instanceof String || value instanceof Integer || value instanceof Long || value instanceof BigInteger)
                || !value.toString().matches("0|[1-9][0-9]*")) throw bad("invalid_field_" + key);
        return value.toString();
    }

    private static long number(JSONObject d, String key, long min, long max) throws IOException, JSONException {
        BigInteger n = new BigInteger(decimal(d, key));
        if (n.compareTo(BigInteger.valueOf(min)) < 0 || n.compareTo(BigInteger.valueOf(max)) > 0) throw bad("invalid_field_" + key);
        return n.longValue();
    }

    private static String uuid(JSONObject d, String key) throws IOException, JSONException {
        String value = text(d, key);
        if (!value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw bad("invalid_field_" + key);
        return value;
    }

    private static String hash(JSONObject d, String key) throws IOException, JSONException {
        String value = text(d, key);
        if (!value.matches("[0-9a-f]{64}")) throw bad("invalid_field_" + key);
        return value;
    }

    private static String token(String value) throws Failure {
        if (value == null || !value.matches("[A-Za-z0-9_-]{43}")) throw bad("invalid_token");
        return value;
    }

    private static String encode(String value) throws IOException { return URLEncoder.encode(value, "UTF-8"); }
    private static long timestamp(String value) throws Failure {
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?(Z|\\+00:00)")) throw bad("invalid_timestamp");
        if (value.endsWith("+00:00")) value = value.substring(0, value.length() - 6) + "Z";
        int dot = value.indexOf('.');
        if (dot >= 0) {
            String fraction = value.substring(dot + 1, value.length() - 1) + "000";
            value = value.substring(0, dot) + "." + fraction.substring(0, 3) + "Z";
        }
        SimpleDateFormat format = new SimpleDateFormat(dot >= 0 ? "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'" : "yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        format.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date date = format.parse(value, position);
        if (date == null || position.getIndex() != value.length()) throw bad("invalid_timestamp");
        return date.getTime();
    }
    private static Failure bad(String code) { return new Failure(0, code); }
}
