package app.kankantv.player;

import android.content.Context;
import android.net.Network;
import android.os.SystemClock;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;

/** Check the playlist URL only. No media body, child playlists or codecs. */
final class Playback {
    static final int TIMEOUT_MS = 4000;
    static final class Result {
        final boolean ok;
        final int status, responseMs;
        final String reason;

        Result(int status, int elapsed, String reason) {
            this.status = status;
            responseMs = Math.max(0, Math.min(60000, elapsed));
            ok = status == 200 || status == 206;
            this.reason = reason;
        }
        static Result failed(String reason) { return new Result(0, 0, reason); }
    }

    private static int elapsed(long start) {
        return (int)(SystemClock.elapsedRealtime() - start);
    }

    static int headers(HttpURLConnection connection, int timeout) throws IOException {
        connection.setUseCaches(false);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(Math.min(2500, timeout));
        connection.setReadTimeout(timeout);
        connection.setRequestMethod("GET");
        connection.setRequestProperty("Range", "bytes=0-0");
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Connection", "close");
        return connection.getResponseCode();
    }

    static Result play(Context context, Network network, String url, AtomicBoolean cancel) {
        long start = SystemClock.elapsedRealtime();
        try {
            URL current = new URL(url);
            for (int redirects=0; redirects<=3; redirects++) {
                if (cancel.get() || !network.equals(Node.wifi(context)))
                    return Result.failed("已中断");
                if (!Catalog.isPublicUrl(current.toString()) || current.getUserInfo()!=null)
                    return new Result(0,elapsed(start),"不支持的地址");
                for (InetAddress ip : network.getAllByName(current.getHost())) {
                    if (!Catalog.isPublicAddress(ip)) return new Result(0,elapsed(start),"非公网地址");
                }
                int left = TIMEOUT_MS - elapsed(start);
                if (left<=0 || cancel.get() || Thread.currentThread().isInterrupted())
                    return new Result(0,elapsed(start),"响应超时");
                HttpURLConnection c=(HttpURLConnection)network.openConnection(current);
                try {
                    int code=headers(c,left);
                    int ms=elapsed(start);
                    if (ms>TIMEOUT_MS) return new Result(0,ms,"响应超时");
                    if (code==301 || code==302 || code==303 || code==307 || code==308) {
                        String location=c.getHeaderField("Location");
                        if (location!=null && redirects<3) {
                            current=new URL(current,location);
                            continue;
                        }
                    }
                    if (code<100 || code>599) return new Result(0,ms,"响应无效");
                    return new Result(code,ms,"HTTP "+code);
                } finally { c.disconnect(); }
            }
        } catch (SocketTimeoutException ignored) {
            return new Result(0,elapsed(start),"响应超时");
        } catch (IOException | SecurityException | IllegalArgumentException ignored) {
            return new Result(0,elapsed(start),"连接失败");
        }
        return new Result(0,elapsed(start),"未获得响应");
    }
}
