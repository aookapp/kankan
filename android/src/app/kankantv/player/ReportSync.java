package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;

final class ReportSync {
    static final String HOST = "sync.host";
    static final String STATUS = "sync.http.status";
    static final String TIME = "sync.http.time";
    static final String LAST_SCOPE = "sync.http.scope";
    private static final String AUTO="communityAuto";
    private static final String SHARED_SINCE="quality.since";
    private static final String CONSENT="quality.recipient";

    private ReportSync(){}

    static boolean available(Context c){
        return Terms.ready(c) && !AppConfig.service(c).isEmpty();
    }

    // A previous private receiver, a one-off submission or permission for local tests
    // never authorizes the public endpoint. Preserve an existing community choice.
    static boolean enabled(Context c){
        SharedPreferences p=Node.prefs(c);
        if(!available(c)||!Terms.testing(c)||!p.getBoolean(AUTO,false))return false;
        if(p.contains(CONSENT))return AppConfig.consentScope(c).equals(p.getString(CONSENT,""));
        return !p.contains(HOST)||p.getBoolean("communityOnly",false);
    }

    static void revoke(SharedPreferences.Editor edit){
        edit.remove(AUTO).remove("httpConsent").remove(SHARED_SINCE).remove(CONSENT)
            .remove(TIME).remove(STATUS).remove(LAST_SCOPE);
    }

    static void setEnabled(Context c, boolean value) {
        if(value && (!available(c)||!Terms.testing(c)))return;
        SharedPreferences p=Node.prefs(c);
        if(value && enabled(c))return;
        SharedPreferences.Editor edit=p.edit();
        revoke(edit);
        if(value){
            edit.putString(CONSENT,AppConfig.consentScope(c)).putBoolean(AUTO,true)
                .putBoolean("quietChecks",true).putLong(SHARED_SINCE,System.currentTimeMillis())
                .remove("quiet."+Node.offsetKey(c)+".finished");
        }
        synchronized(AutoReports.class){
            edit.apply();
            AutoReports.clear(c);
        }
    }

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

    private static final int MAX_BATCH=2000;

    // Only measurements of publisher-provided public URLs on this network are eligible.
    static boolean shareable(Catalog.Entry e) {
        return ChannelGuide.sourceScope(e).isEmpty() && Catalog.isPublicUrl(e.url);
    }

    // Never serialize a local row directly: labels, URLs and diagnostic strings are private.
    private static JSONObject sample(String stored, Catalog.Entry item, String network, long since, long now) throws JSONException {
        if (stored == null) return null;
        JSONObject row = new JSONObject(stored);
        if (!ChannelGuide.sameMeasurement(row,network,item)) return null;
        long time = row.optLong("time");
        if (time < since || time <= now - 7L * 86400000 || time > now || !row.has("ok")) return null;
        if (!row.has("status") || !row.has("responseMs")) return null;
        int code=row.getInt("status");
        return new JSONObject().put("id", item.id).put("time", time).put("ok", code==200 || code==206)
                .put("status", code).put("responseMs", row.getInt("responseMs"));
    }

    static List<JSONObject> batches(Context c, long now) throws JSONException {
        SharedPreferences p = Node.prefs(c);
        String network=ChannelGuide.scope(c), prefix=Node.resultKey(c,"");
        long since=p.getLong(SHARED_SINCE,0L);
        String profile = Node.profile(c), region = Node.region(c), carrier = Node.carrier(c);
        if ("extra".equals(profile)) return new ArrayList<>();
        if (!profile.matches("hn|cn|custom|all")
                || !region.matches("00|1[1-5]|2[1-3]|3[1-7]|4[1-6]|5[0-4]|6[1-5]|71|81|82")
                || !carrier.matches("mobile|unicom|telecom|other|unknown")) {
            throw new JSONException("Invalid location or profile");
        }
        List<JSONObject> bodies = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        JSONArray items = new JSONArray();
        for (Catalog.Entry e : Node.load(c)) {
            if (!shareable(e) || !seen.add(e.id)) continue;
            JSONObject item;
            try { item=sample(p.getString(prefix+e.id,null),e,network,since,now); }
            catch(JSONException|ClassCastException malformed){ continue; }
            if (item == null) continue;
            if (items.length() == MAX_BATCH) items = new JSONArray();
            if (items.length() == 0) {
                JSONObject body = new JSONObject().put("metric","http").put("samples", items);
                body.put("profile", profile).put("region", region).put("carrier", carrier);
                bodies.add(body);
            }
            items.put(item);
        }
        return bodies;
    }

    private static final class UploadError extends Exception {
        UploadError(String message) { super(message); }
    }

    private static void requireNetwork(Context c,Network n,AtomicBoolean cancel) throws UploadError {
        if(cancel.get() || !enabled(c) || !Node.unmetered(c,n) || !Regional.active(c,n))
            throw new UploadError("同步已暂停");
    }

    static int send(Context c, SharedPreferences p, Network n, AtomicBoolean cancel,
                    JSONObject body, int count) throws Exception {
        requireNetwork(c,n,cancel);
        if (!"http".equals(body.optString("metric")) || !Node.profile(c).equals(body.optString("profile"))
                || !Node.region(c).equals(body.optString("region")) || !Node.carrier(c).equals(body.optString("carrier")))
            throw new UploadError("检测范围已变化");
        byte[] data=body.toString().getBytes(UTF_8);
        URL target=new URL(origin(AppConfig.service(c))+"/v1/community");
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
            requireNetwork(c, n, cancel);
            try (OutputStream out = h.getOutputStream()) {
                requireNetwork(c,n,cancel);
                out.write(data);
            }
            int code = h.getResponseCode();
            if (code == 429) throw new UploadError("上传过于频繁，请稍后再试");
            if (code == 401 || code == 403 || code == 404 || code == 405 || code >= 500)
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
