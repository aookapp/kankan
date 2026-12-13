package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;

final class ReportSync {
    static final String DEFAULT_ORIGIN = "https://node.example.org";
    static final String HOST = "sync.host";
    static final String STATUS = "sync.status";
    static final String TIME = "sync.time";
    private static final String TOKEN = "sync.sealed";
    private static final String IV = "sync.iv";
    private static final String ALIAS = "kankan.report.v1";

    static String origin(String text) {
        URI uri = URI.create(text.trim());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                uri.getRawUserInfo() != null || uri.getRawFragment() != null ||
                uri.getRawQuery() != null || uri.getPort() == 0 || uri.getPort() > 65535 ||
                uri.getRawAuthority().endsWith(":") ||
                !(uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))) {
            throw new IllegalArgumentException();
        }
        return "https://" + uri.getRawAuthority();
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (!keys.containsAlias(ALIAS) && create) {
            KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            return gen.generateKey();
        }
        return (SecretKey) keys.getKey(ALIAS, null);
    }

    static void configure(Context c, String address, String token) throws Exception {
        String host = origin(address);
        if (!token.matches("[!-~]{32,512}")) throw new IllegalArgumentException();
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE, key(true));
        aes.updateAAD(host.getBytes(UTF_8));
        String sealed = Base64.encodeToString(aes.doFinal(token.getBytes(UTF_8)), Base64.NO_WRAP);
        synchronized (Node.class) {
            if (Node.busy) throw new IllegalStateException();
            Node.prefs(c).edit().putString(HOST, host).putString(TOKEN, sealed)
                .putString(IV, Base64.encodeToString(aes.getIV(), Base64.NO_WRAP))
                .putString(STATUS, "已开启 · 等待同步").remove(TIME).apply();
        }
    }

    static void clear(SharedPreferences.Editor edit) {
        edit.remove(HOST).remove(TOKEN).remove(IV).remove(STATUS).remove(TIME);
    }

    private static String authorization(SharedPreferences p, String host) throws Exception {
        byte[] iv = Base64.decode(p.getString(IV, ""), Base64.NO_WRAP);
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, iv));
        aes.updateAAD(host.getBytes(UTF_8));
        byte[] sealed = Base64.decode(p.getString(TOKEN, ""), Base64.NO_WRAP);
        return "Bearer " + new String(aes.doFinal(sealed), UTF_8);
    }

    private static final int MAX_BATCH = 2000;

    static boolean privateMode(Context c) {
        SharedPreferences prefs = Node.prefs(c);
        String profile = Node.profile(c);
        return prefs.contains(HOST) && !prefs.getBoolean("communityOnly", false)
                && ("hn".equals(profile) || "all".equals(profile))
                && "41".equals(Node.region(c)) && "mobile".equals(Node.carrier(c));
    }

    // Never serialize a local row directly: labels, URLs and diagnostic strings are private.
    private static JSONObject sample(String stored, String id, long now) throws JSONException {
        if (stored == null) return null;
        JSONObject row = new JSONObject(stored);
        long time = row.optLong("time");
        if (time <= now - 7L * 86400000 || time > now || !row.has("ok")) return null;
        boolean ok = row.getBoolean("ok");
        return new JSONObject().put("id", id).put("time", time).put("ok", ok)
                .put("firstMs", ok ? row.getInt("firstMs") : -1)
                .put("width", ok ? row.getInt("width") : 0)
                .put("height", ok ? row.getInt("height") : 0);
    }

    static JSONObject payload(SharedPreferences p, List<Catalog.Entry> entries, long now) throws JSONException {
        JSONArray samples = new JSONArray();
        for (Catalog.Entry entry : entries) {
            JSONObject item = sample(p.getString("r." + entry.id, null), entry.id, now);
            if (item != null) samples.put(item);
        }
        return new JSONObject().put("samples", samples);
    }

    static List<JSONObject> batches(Context c, long now) throws JSONException {
        SharedPreferences p = Node.prefs(c);
        boolean family = privateMode(c);
        String profile = Node.profile(c), region = Node.region(c), carrier = Node.carrier(c);
        if (!profile.matches("hn|cn|custom|all")
                || !region.matches("00|1[1-5]|2[1-3]|3[1-7]|4[1-6]|5[0-4]|6[1-5]|71|81|82")
                || !carrier.matches("mobile|unicom|telecom|other|unknown")) {
            throw new JSONException("Invalid location or profile");
        }
        Set<String> henan = new HashSet<>();
        if (family) for (Catalog.Entry e : Node.henan(c)) henan.add(e.id);
        List<JSONObject> bodies = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        JSONArray items = new JSONArray();
        for (Catalog.Entry e : Node.load(c)) {
            if ((family && !henan.contains(e.id)) || !seen.add(e.id)) continue;
            JSONObject item = sample(p.getString(Node.resultKey(c, e.id), null), e.id, now);
            if (item == null) continue;
            if (items.length() == MAX_BATCH) items = new JSONArray();
            if (items.length() == 0) {
                JSONObject body = new JSONObject().put("samples", items);
                if (!family) body.put("profile", profile).put("region", region).put("carrier", carrier);
                bodies.add(body);
            }
            items.put(item);
        }
        return bodies;
    }

    static String upload(Context c, Network network, AtomicBoolean cancel) {
        SharedPreferences p = Node.prefs(c);
        int submitted = 0, accepted = 0;
        String message;
        boolean complete = false;
        try {
            List<JSONObject> bodies = batches(c, System.currentTimeMillis());
            for (JSONObject body : bodies) {
                int size = body.getJSONArray("samples").length();
                accepted += send(c, p, network, cancel, body, size);
                submitted += size;
            }
            complete = true;
            message = submitted == 0 ? "近 7 天暂无符合条件的检测结果"
                    : "上传成功 · 提交 " + submitted + " 条，新增 " + accepted + " 条";
        } catch (UploadError e) {
            message = e.getMessage();
        } catch (Exception e) {
            message = "上传失败，请检查网络或同步配置后重试";
        }
        if (submitted > 0 && !complete) message = "已提交 " + submitted + " 条 · " + message;
        p.edit().putString(STATUS, message).putLong(TIME, System.currentTimeMillis()).apply();
        return message;
    }

    private static final class UploadError extends Exception {
        UploadError(String message) { super(message); }
    }

    private static void requireNetwork(Context c, Network n, AtomicBoolean cancel) throws UploadError {
        if (cancel.get()) throw new UploadError("已取消上传");
        if (n == null || !n.equals(Node.wifi(c)) || !Node.atHome(c))
            throw new UploadError("上传暂停 · 请连接检测网络");
    }

    private static int send(Context c, SharedPreferences p, Network n, AtomicBoolean cancel,
                            JSONObject body, int count) throws Exception {
        requireNetwork(c, n, cancel);
        boolean community = body.has("profile");
        boolean expectedCommunity = !privateMode(c);
        if (community != expectedCommunity) throw new UploadError("同步配置变化，请重新上传");
        byte[] data = body.toString().getBytes(UTF_8);
        URL target = community ? new URL(DEFAULT_ORIGIN + "/v1/community")
                : new URL(origin(p.getString(HOST, "")) + "/v1/report");
        HttpsURLConnection h = (HttpsURLConnection) n.openConnection(target);
        try {
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(8000);
            h.setReadTimeout(10000);
            h.setUseCaches(false);
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setFixedLengthStreamingMode(data.length);
            h.setRequestProperty("Content-Type", "application/json");
            if (!community) {
                String host = origin(p.getString(HOST, ""));
                if (!target.toString().equals(host + "/v1/report"))
                    throw new UploadError("服务地址变化，请重新上传");
                h.setRequestProperty("Authorization", authorization(p, host));
            }
            requireNetwork(c, n, cancel);
            try (OutputStream out = h.getOutputStream()) { out.write(data); }
            int code = h.getResponseCode();
            if (code == 429) throw new UploadError("上传过于频繁，请稍后再试");
            if (!community && (code == 401 || code == 403))
                throw new UploadError("授权失败 · 请重新配置写入令牌");
            if (community && (code == 401 || code == 403 || code == 404 || code == 405 || code >= 500))
                throw new UploadError("社区服务暂未就绪，请稍后重试");
            if (code != 200) throw new UploadError("上传失败（HTTP " + code + "），请稍后重试");
            try {
                JSONObject reply = new JSONObject(new String(Node.read(h.getInputStream()), UTF_8));
                int accepted = reply.getInt("accepted");
                if (accepted < 0 || accepted > count) throw new JSONException("Invalid count");
                return accepted;
            } catch (JSONException e) {
                throw new UploadError("服务暂未就绪，请稍后重试");
            }
        } finally { h.disconnect(); }
    }
}
