package ai.qiaomu.sip;

import android.content.Context;
import android.util.Base64;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * RFC 4918 WebDAV transport compatible with Sip desktop `_sip/sync/*.json` layout.
 * Syncs subscriptions, reading_state, highlights, vocab, and portable settings cleanly over HTTPS.
 */
public final class SipWebDavSync {
    private static final String[][] DOMAIN_FILES = {
            {"subscriptions", "_sip/sync/subscriptions.json"},
            {"readingState", "_sip/sync/reading_state.json"},
            {"highlights", "_sip/sync/highlights.json"},
            {"vocab", "_sip/sync/vocab.json"},
            {"settings", "_sip/sync/settings.json"},
    };

    private SipWebDavSync() {}

    static String normalizeRootUrl(String baseUrl, String remoteDir) {
        if (baseUrl == null) throw new IllegalArgumentException("请先配置 WebDAV 地址");
        String base = baseUrl.trim().replaceAll("/+$", "");
        if (!base.startsWith("https://")) {
            throw new IllegalArgumentException("WebDAV 同步要求使用 HTTPS 地址");
        }
        String dir = remoteDir == null ? "" : remoteDir.trim();
        StringBuilder cleanDir = new StringBuilder();
        for (String seg : dir.split("/")) {
            String s = seg.trim();
            if (s.isEmpty() || ".".equals(s) || "..".equals(s)) continue;
            cleanDir.append('/').append(encodeSegment(s));
        }
        String dirPath = cleanDir.toString();
        if (!dirPath.isEmpty() && !base.endsWith(dirPath)) {
            return base + dirPath;
        }
        return base;
    }

    static String buildTargetUrl(String rootUrl, String relPath) {
        StringBuilder sb = new StringBuilder(rootUrl.replaceAll("/+$", ""));
        for (String seg : relPath.split("/")) {
            String s = seg.trim();
            if (s.isEmpty()) continue;
            sb.append('/').append(encodeSegment(s));
        }
        return sb.toString();
    }

    private static String encodeSegment(String seg) {
        try {
            return URLEncoder.encode(seg, "UTF-8").replace("+", "%20");
        } catch (Exception ignored) {
            return seg;
        }
    }

    private static String basicAuthHeader(String user, String pass) {
        if ((user == null || user.isEmpty()) && (pass == null || pass.isEmpty())) return "";
        String raw = (user == null ? "" : user) + ":" + (pass == null ? "" : pass);
        return "Basic " + Base64.encodeToString(raw.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static void mkcol(String targetUrl, String auth) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(targetUrl).openConnection();
            conn.setRequestMethod("MKCOL");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", "Sip-WebDAV/1.0 (Android)");
            if (!auth.isEmpty()) conn.setRequestProperty("Authorization", auth);
            conn.getResponseCode();
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static JSONObject getJsonOrNull(String targetUrl, String auth) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(targetUrl).openConnection();
        try {
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", "Sip-WebDAV/1.0 (Android)");
            if (!auth.isEmpty()) conn.setRequestProperty("Authorization", auth);
            int code = conn.getResponseCode();
            if (code == 404) return null;
            if (code == 401 || code == 403) {
                throw new IllegalArgumentException("WebDAV 认证失败 (HTTP " + code + ")");
            }
            if (code < 200 || code >= 300) {
                throw new IllegalArgumentException("WebDAV 读取失败 (HTTP " + code + ")");
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                String body = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
                return body.isEmpty() ? null : new JSONObject(body);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static void putJson(String targetUrl, String auth, JSONObject payload) throws Exception {
        byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(targetUrl).openConnection();
        try {
            conn.setRequestMethod("PUT");
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(bytes.length);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(25000);
            conn.setRequestProperty("User-Agent", "Sip-WebDAV/1.0 (Android)");
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (!auth.isEmpty()) conn.setRequestProperty("Authorization", auth);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalArgumentException("WebDAV 写入失败 (HTTP " + code + ")");
            }
        } finally {
            conn.disconnect();
        }
    }

    public static SipCoreBridge.SyncMergeOutcome syncNow(Context context) throws Exception {
        String coreDb = new java.io.File(context.getFilesDir(), "sip-core.db").getAbsolutePath();
        if (!SipCoreBridge.initStore(coreDb)) {
            throw new IllegalStateException("共享内核未就绪");
        }
        String baseUrl = SipCredentialStore.getWebDavUrl(context);
        String remoteDir = SipCredentialStore.getWebDavDir(context);
        String user = SipCredentialStore.getWebDavUser(context);
        String pass = SipCredentialStore.getWebDavPassword(context);
        String rootUrl = normalizeRootUrl(baseUrl, remoteDir);
        String auth = basicAuthHeader(user, pass);

        mkcol(rootUrl + "/", auth);
        mkcol(buildTargetUrl(rootUrl, "_sip") + "/", auth);
        mkcol(buildTargetUrl(rootUrl, "_sip/sync") + "/", auth);

        JSONObject remoteBundle = new JSONObject();
        for (String[] pair : DOMAIN_FILES) {
            JSONObject domainObj = getJsonOrNull(buildTargetUrl(rootUrl, pair[1]), auth);
            if (domainObj != null) {
                remoteBundle.put(pair[0], domainObj);
            }
        }

        long now = System.currentTimeMillis();
        SipCoreBridge.SyncMergeOutcome outcome =
                SipCoreBridge.mergeRemoteSyncBundle(remoteBundle.toString(), now);

        for (String[] pair : DOMAIN_FILES) {
            if (outcome.mergedBundle.has(pair[0]) && !outcome.mergedBundle.isNull(pair[0])) {
                putJson(buildTargetUrl(rootUrl, pair[1]), auth, outcome.mergedBundle.getJSONObject(pair[0]));
            }
        }
        return outcome;
    }
}
