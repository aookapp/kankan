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
import java.util.List;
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
        if (!token.matches("[!-~]{16,512}")) throw new IllegalArgumentException();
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

    // Build from an allowlist; local report labels, reasons and URLs stay on the device.
    static JSONObject payload(SharedPreferences p, List<Catalog.Entry> entries, long now) throws JSONException {
        JSONArray samples = new JSONArray();
        for (Catalog.Entry entry : entries) {
            String stored = p.getString("r." + entry.id, null);
            if (stored == null) continue;
            JSONObject row = new JSONObject(stored);
            long time = row.optLong("time");
            if (time <= now - 7L * 86400000 || time > now || !row.has("ok")) continue;
            boolean ok = row.getBoolean("ok");
            samples.put(new JSONObject().put("id", entry.id).put("time", time).put("ok", ok)
                    .put("firstMs", ok ? row.getInt("firstMs") : -1)
                    .put("width", ok ? row.getInt("width") : 0)
                    .put("height", ok ? row.getInt("height") : 0));
        }
        return new JSONObject().put("samples", samples);
    }

    static String upload(Context c, Network network, AtomicBoolean cancel) {
        SharedPreferences p = Node.prefs(c);
        String message;
        try {
            JSONObject body = payload(p, Node.load(c), System.currentTimeMillis());
            int count = body.getJSONArray("samples").length();
            message = count == 0 ? "近 7 天暂无检测结果"
                    : send(c, p, network, cancel, body.toString().getBytes(UTF_8), count);
        } catch (Exception e) {
            message = "同步失败，下批重试 · 请检查网络及配置";
        }
        p.edit().putString(STATUS, message).putLong(TIME, System.currentTimeMillis()).apply();
        return message;
    }

    private static String send(Context c, SharedPreferences p, Network n, AtomicBoolean cancel,
                               byte[] data, int count) throws Exception {
        if (cancel.get() || n == null || !n.equals(Node.wifi(c)) || !Node.atHome(c))
            return "同步暂停 · 请连接家庭 Wi-Fi";
        String host = origin(p.getString(HOST, ""));
        HttpsURLConnection h = (HttpsURLConnection) n.openConnection(new URL(host + "/v1/report"));
        try {
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(8000);
            h.setReadTimeout(10000);
            h.setUseCaches(false);
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setFixedLengthStreamingMode(data.length);
            h.setRequestProperty("Content-Type", "application/json");
            h.setRequestProperty("Authorization", authorization(p, host));
            if (cancel.get() || !n.equals(Node.wifi(c)) || !Node.atHome(c)) return "同步已暂停";
            try (OutputStream out = h.getOutputStream()) { out.write(data); }
            int code = h.getResponseCode();
            if (code == 401 || code == 403) return "授权失败 · 请重新配置写入令牌";
            if (code != 200) return "同步失败（HTTP " + code + "）· 下批重试";
            JSONObject reply = new JSONObject(new String(Node.read(h.getInputStream()), UTF_8));
            int accepted = reply.getInt("accepted");
            if (accepted < 0 || accepted > count) throw new JSONException("Invalid count");
            return "同步成功 · 提交 " + count + " 条，接收 " + accepted + " 条";
        } finally { h.disconnect(); }
    }
}
