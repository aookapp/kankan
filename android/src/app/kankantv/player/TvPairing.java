package app.kankantv.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import org.json.JSONArray;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

/** Temporary TV controller. The browser gets only display labels and list indices. */
final class TvPairing {
    interface Listener {
        void onSelect(ChannelGuide.Channel item);
        void onFavoritesChanged();
        void onImported();
        default void onStateChanged() {}
    }

    static final long DURATION = 5 * 60_000L;
    private static final int LIMIT = 1024 * 1024;
    private final Activity activity;
    private final List<ChannelGuide.Channel> channels;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile Session current;

    TvPairing(Activity activity, List<ChannelGuide.Channel> all, Listener listener) {
        this.activity = activity;
        this.channels = new ArrayList<>(all);
        this.listener = listener;
    }

    static final class Gate {
        final String pin;
        final String qr;
        final long expires;
        private String key;
        private int attempts = 5;

        Gate(long now) {
            pin = String.format(Locale.ROOT, "%06d", new SecureRandom().nextInt(1000000));
            qr = UUID.randomUUID().toString();
            expires = now + DURATION;
        }

        synchronized String exchange(String code, long now) {
            if (now >= expires || attempts == 0 || key != null) return null;
            if (!pin.equals(code) && !qr.equals(code)) {
                attempts--;
                return null;
            }
            key = UUID.randomUUID().toString();
            return key;
        }

        synchronized boolean accepts(String ticket, long now) {
            return now < expires && key != null && key.equals(ticket);
        }

        synchronized boolean locked() { return attempts == 0; }
    }

    static boolean sameLan(InetAddress local, int prefix, InetAddress peer) {
        if (!(local instanceof Inet4Address) || !(peer instanceof Inet4Address)
                || !local.isSiteLocalAddress() || !peer.isSiteLocalAddress()
                || prefix <= 0 || prefix > 32) return false;
        byte[] a = local.getAddress(), b = peer.getAddress();
        for (int bit = 0; bit < prefix; bit++) {
            if (((a[bit / 8] ^ b[bit / 8]) & (128 >>> (bit % 8))) != 0) return false;
        }
        return true;
    }

    boolean isOpen() { return current != null; }

    void show() {
        if (isOpen()) return;
        Network network = Node.wifi(activity);
        if (network != null && Node.tv(activity)) {
            LinkProperties props = activity.getSystemService(ConnectivityManager.class).getLinkProperties(network);
            if (props != null) for (LinkAddress link : props.getLinkAddresses()) {
                if (sameLan(link.getAddress(), link.getPrefixLength(), link.getAddress())) {
                    Session s = new Session(network, link);
                    current = s;
                    listener.onStateChanged();
                    ui.postDelayed(s.expire, DURATION);
                    new Thread(s, "KankanPair").start();
                    return;
                }
            }
        }
        tip("电视需连接家庭 Wi-Fi 或有线局域网");
    }

    void close() {
        Session s = current;
        if (s == null) return;
        current = null;
        ui.removeCallbacks(s.expire);
        if (s.dialog != null) s.dialog.dismiss();
        if (s.confirm != null) s.confirm.dismiss();
        s.clients.shutdownNow();
        quietly(s.server);
        for (Socket client : s.sockets) quietly(client);
        listener.onStateChanged();
    }

    private void tip(String message) { Toast.makeText(activity, message, Toast.LENGTH_SHORT).show(); }

    private static void quietly(Closeable target) {
        try { if (target != null) target.close(); } catch (IOException ignored) {}
    }

    private final class Session implements Runnable {
        final Network network;
        final LinkAddress link;
        final Gate gate = new Gate(SystemClock.elapsedRealtime());
        final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
        final ThreadPoolExecutor clients = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(4));
        final Runnable expire = () -> {
            if (current == this) {
                close();
                tip("手机管理已结束");
            }
        };
        volatile ServerSocket server;
        String host;
        AlertDialog dialog, confirm;

        Session(Network network, LinkAddress link) { this.network = network; this.link = link; }

        boolean active() {
            return current == this && SystemClock.elapsedRealtime() < gate.expires
                    && network.equals(Node.wifi(activity));
        }

        @Override public void run() {
            try (ServerSocket socket = new ServerSocket(0, 4, link.getAddress())) {
                server = socket;
                socket.setSoTimeout(1000);
                host = link.getAddress().getHostAddress() + ":" + socket.getLocalPort();
                Bitmap qr = qrCode("http://" + host + "/#" + gate.qr);
                ui.post(() -> { if (active()) present(qr); });
                while (active()) {
                    Socket client;
                    try { client = socket.accept(); } catch (SocketTimeoutException ignored) { continue; }
                    if (!sameLan(link.getAddress(), link.getPrefixLength(), client.getInetAddress())) {
                        quietly(client);
                        continue;
                    }
                    sockets.add(client);
                    try {
                        clients.execute(() -> {
                            try (Socket connection = client) {
                                connection.setSoTimeout(3500);
                                if (active()) handle(connection);
                            } catch (Exception ignored) {
                                // A disconnected phone must not end the TV session.
                            } finally { sockets.remove(client); }
                        });
                    } catch (RejectedExecutionException full) { sockets.remove(client); quietly(client); }
                }
            } catch (Exception failure) {
                ui.post(() -> {
                    if (current == this) { close(); tip("手机管理未能启动，请检查局域网连接"); }
                });
            } finally { ui.post(expire); }
        }

        void present(Bitmap bitmap) {
            int size = Math.round(activity.getResources().getDisplayMetrics().density * 164);
            LinearLayout box = new LinearLayout(activity);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER);
            ImageView icon = new ImageView(activity);
            icon.setImageBitmap(bitmap);
            icon.setContentDescription("手机管理配对二维码");
            box.addView(icon, size, size);
            TextView text = new TextView(activity);
            text.setTextSize(16);
            text.setGravity(Gravity.CENTER);
            text.setText("手机连接同一家庭网络后扫码，或浏览器打开\nhttp://" + host +
                    "\n配对码   " + gate.pin + "\n仅限可信局域网，HTTP 明文传输，5 分钟后关闭");
            box.addView(text);
            dialog = new AlertDialog.Builder(activity).setTitle("手机管理电视").setView(box)
                    .setNegativeButton("结束管理", (d,w) -> close())
                    .setOnCancelListener(d -> { if (current == this) close(); }).show();
        }

        void handle(Socket socket) throws Exception {
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            Request r = Request.parse(in, host);
            if (r.path.equals("/")) { reply(out, 200, PAGE, true); return; }
            if (!active()) return;
            if (r.path.equals("/pair")) {
                String token = gate.exchange(r.ticket, SystemClock.elapsedRealtime());
                reply(out, token == null ? 403 : 200, token == null ? "配对码无效或已使用" : token, false);
                if (gate.locked()) ui.post(expire);
                if (token != null) ui.post(() -> {
                    if (active()) {
                        if (dialog != null) dialog.dismiss();
                        tip("手机已连接 · 再按手机管理可结束");
                    }
                });
                return;
            }
            if (!gate.accepts(r.ticket, SystemClock.elapsedRealtime())) {
                reply(out, 403, "请重新配对", false);
                return;
            }
            if (r.path.equals("/end")) {
                reply(out, 200, "已结束", false);
                ui.post(expire);
                return;
            }
            if (r.path.equals("/list")) {
                JSONArray rows = new JSONArray();
                for (ChannelGuide.Channel ch : channels) {
                    rows.put(new JSONArray().put(label(ch.name)).put(label(ch.group))
                            .put(ChannelGuide.favorite(activity, ch.id)));
                }
                reply(out, 200, rows.toString(), false);
                return;
            }
            if (r.path.equals("/import")) {
                if (Node.busy) { reply(out, 409, "请先停止电视检测", false); return; }
                byte[] data = new byte[r.size];
                new DataInputStream(in).readFully(data);
                int count;
                try { count = Node.parse(data).size(); }
                catch (IOException bad) { reply(out, 400, "请选择有效的 UTF-8 M3U 文件", false); return; }
                FutureTask<String> request = new FutureTask<>(() -> ask(data, count));
                ui.post(request);
                reply(out, 200, request.get(3, TimeUnit.SECONDS), false);
                return;
            }
            int index = r.index;
            if (index < 0 || index >= channels.size()) { reply(out, 400, "频道不存在", false); return; }
            ChannelGuide.Channel selected = channels.get(index);
            FutureTask<String> action = new FutureTask<>(() -> {
                if (!active() || confirm != null) return "请先在电视上完成操作";
                if (r.path.equals("/select")) {
                    listener.onSelect(selected);
                    return "已切换至 " + label(selected.name);
                }
                boolean add = r.path.equals("/save");
                if (ChannelGuide.favorite(activity, selected.id) != add) {
                    ChannelGuide.toggleFavorite(activity, selected.id);
                    listener.onFavoritesChanged();
                }
                return add ? "已收藏" : "已取消收藏";
            });
            ui.post(action);
            reply(out, 200, action.get(3, TimeUnit.SECONDS), false);
        }

        String ask(byte[] data, int count) {
            if (!active() || Node.busy || confirm != null) return "电视正忙，请稍后再试";
            confirm = new AlertDialog.Builder(activity).setTitle("导入手机发送的列表？")
                    .setMessage("共 " + count + " 个地址。确认后覆盖扩展列表并切换播放，河南和全国列表不变。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确认导入", (d,w) -> {
                        if (!active() || Node.busy) { tip("会话已结束或检测仍在进行"); return; }
                        try {
                            Lists.saveExtra(activity, data);
                            close();
                            listener.onImported();
                        } catch (IOException e) { tip("导入失败，原列表已保留"); }
                    }).show();
            confirm.setOnDismissListener(d -> confirm = null);
            return "请在电视上确认导入。成功后会话自动结束";
        }
    }

    static String label(String text) {
        if (text.contains("://")) return "未命名";
        return text.length() <= 100 ? text : text.substring(0,100);
    }

    static final class Request {
        final String path, ticket;
        final int size, index;
        Request(String path, String ticket, int size, int index) {
            this.path = path; this.ticket = ticket; this.size = size; this.index = index;
        }

        static Request parse(InputStream in, String host) throws IOException {
            ByteArrayOutputStream headers = new ByteArrayOutputStream();
            int last = 0;
            while (last != 0x0d0a0d0a) {
                int ch = in.read();
                if (ch < 0 || headers.size() >= 8192) throw new IOException();
                headers.write(ch);
                last = (last << 8) | ch;
            }
            String[] lines = headers.toString("US-ASCII").split("\r\n");
            String[] first = lines[0].split(" ");
            if (first.length != 3 || !first[2].equals("HTTP/1.1")) throw new IOException();
            Map<String,String> h = new HashMap<>();
            for (int i=1;i<lines.length;i++) {
                int sep = lines[i].indexOf(':');
                if (sep < 1) throw new IOException();
                String name = lines[i].substring(0,sep).trim().toLowerCase(Locale.ROOT);
                if (h.put(name, lines[i].substring(sep+1).trim()) != null) throw new IOException();
            }
            if (!host.equals(h.get("host")) || h.containsKey("transfer-encoding")) throw new IOException();
            if (first[0].equals("GET") && first[1].equals("/")) return new Request("/", "", 0, -1);
            if (!first[0].equals("POST") || !("http://" + host).equals(h.get("origin"))
                    || !h.containsKey("x-session")) throw new IOException();
            String route = first[1];
            if (!route.matches("/(pair|list|select|save|remove|import|end)")) throw new IOException();
            int size, index;
            try {
                size = Integer.parseInt(h.getOrDefault("content-length", "0"));
                index = Integer.parseInt(h.getOrDefault("x-index", "-1"));
            } catch (NumberFormatException e) { throw new IOException(); }
            if (route.equals("/import") ? size <= 0 || size > LIMIT : size != 0) throw new IOException();
            return new Request(route, h.get("x-session"), size, index);
        }
    }

    private static void reply(OutputStream out, int status, String body, boolean html) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Error")
            + "\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer"
            + "\r\nContent-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"
            + "\r\nX-Content-Type-Options: nosniff\r\nContent-Type: " + (html ? "text/html" : "text/plain")
            + "; charset=utf-8\r\nContent-Length: " + bytes.length + "\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private static Bitmap qrCode(String url) throws Exception {
        BitMatrix matrix = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 420, 420);
        int w = matrix.getWidth();
        int[] pixels = new int[w*w];
        for (int y=0; y<w; y++) for (int x=0; x<w; x++)
            pixels[y*w+x] = matrix.get(x,y) ? Color.BLACK : Color.WHITE;
        return Bitmap.createBitmap(pixels, w,w, Bitmap.Config.ARGB_8888);
    }

    static final String PAGE =
        "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
        "<title>看看 · 电视遥控</title>" +
        "<style>" +
        "*{box-sizing:border-box}body{margin:0 auto;max-width:620px;color:#143a34;background:#f3f7f6;font:16px system-ui;padding:0 16px 32px}" +
        "h1{font-size:23px;margin:0}small{display:block;color:#607c76;margin:6px 0 12px}" +
        "header{position:sticky;top:0;background:#f3f7f6;padding:18px 0 10px}" +
        "section,article,summary{display:flex;align-items:center;gap:8px}" +
        "input,button,summary{border:0;border-radius:13px;background:white;color:inherit;padding:12px;font:inherit;min-height:46px}" +
        "input{flex:1;min-width:0}button{cursor:pointer;background:#096957;color:white;font-weight:600}" +
        "article{background:white;padding:6px 8px;border-radius:14px;margin:7px 0}" +
        "article button{background:transparent;color:#143a34}article button:first-child{text-align:left;flex:1;overflow-wrap:anywhere}" +
        "article button:last-child{color:#096957;font-size:24px;padding:0 10px}" +
        "article small{font-size:12px;font-weight:400;margin:3px 0 0}#msg{color:#096957;font-size:14px;padding:8px 0;min-height:35px}" +
        "#end{float:right;background:#e1eeea;color:#096957;font-size:14px}" +
        "details{margin:8px 0}summary{font-size:14px;cursor:pointer}input[type=file]{width:100%;margin-bottom:6px}" +
        "[hidden]{display:none!important}" +
        "</style>" +
        "<header><button id=\"end\" hidden>结束</button><h1>看看 · 电视遥控</h1>" +
        "<small>同一家庭网络 · 限时 5 分钟 · 仅本机管理</small>" +
        "<section id=\"login\"><input id=\"pin\" placeholder=\"电视上的六位配对码\" inputmode=\"numeric\" maxlength=\"6\"><button id=\"join\">连接</button></section>" +
        "<section id=\"filters\" hidden><input id=\"search\" type=\"search\" placeholder=\"搜频道或分组\"><button id=\"saved\">只看收藏</button></section>" +
        "<div role=\"status\" id=\"msg\"></div></header>" +
        "<div id=\"controls\" hidden>" +
        "<details><summary>发送自有 M3U 至电视</summary><small>仅发送有权使用的列表，限 1 MiB。局域网 HTTP 明文传输，勿发送敏感链接。电视确认后替换扩展列表。</small>" +
        "<input id=\"file\" type=\"file\" accept=\".m3u,.m3u8\"><button id=\"send\">发送并等待电视确认</button></details>" +
        "<main id=\"rows\"></main></div>" +
        "<script>" +
        "const $=id=>document.getElementById(id),say=s=>$('msg').textContent=s;" +
        "let key='', data=[], favorites=false, pending=false;" +
        "async function call(path,i=-1,body=null){" +
        " const r=await fetch('/'+path,{method:'POST',headers:{'X-Session':key,'X-Index':String(i)},body});" +
        " const text=await r.text();" +
        " if(!r.ok)throw Error(text);" +
        " return text;" +
        "}" +
        "async function run(fn){" +
        " if(pending)return;" +
        " pending=true;" +
        " try{await fn()}catch(e){say(e instanceof TypeError?'连接已断开，请重新打开电视配对':e.message)}" +
        " finally{pending=false}" +
        "}" +
        "function draw(){" +
        " const list=$('rows'), term=$('search').value.trim().toLowerCase();" +
        " list.textContent='';" +
        " data.forEach(([name,group,star],i)=>{" +
        "  if((favorites&&!star)||!(name+' '+group).toLowerCase().includes(term))return;" +
        "  const row=document.createElement('article'),watch=document.createElement('button'),sub=document.createElement('small'),save=document.createElement('button');" +
        "  watch.textContent='▶  '+name;sub.textContent=group;watch.appendChild(sub);" +
        "  watch.onclick=()=>run(async()=>say(await call('select',i)));" +
        "  save.textContent=star?'★':'☆';save.setAttribute('aria-label',(star?'取消收藏':'收藏')+name);" +
        "  save.onclick=()=>run(async()=>{const result=await call(star?'remove':'save',i);say(result);if(result==='已收藏'||result==='已取消收藏'){data[i][2]=!star;draw()}});" +
        "  row.append(watch,save);list.append(row);" +
        " });" +
        " if(!list.childElementCount)list.textContent='暂无匹配频道';" +
        "}" +
        "function join(code){" +
        " if(!code)return say('请输入配对码');" +
        " run(async()=>{" +
        "  key=code;key=await call('pair');data=JSON.parse(await call('list'));" +
        "  $('login').hidden=true;$('filters').hidden=$('controls').hidden=$('end').hidden=false;" +
        "  draw();say('已连接，点频道切台，点星标收藏');" +
        " });" +
        "}" +
        "$('join').onclick=()=>join($('pin').value.trim());" +
        "$('search').oninput=draw;" +
        "$('saved').onclick=()=>{favorites=!favorites;$('saved').textContent=favorites?'全部频道':'只看收藏';draw()};" +
        "$('send').onclick=()=>run(async()=>{" +
        " const f=$('file').files[0];if(!f||!f.size||f.size>1048576)return say('请选择不超过 1 MiB 的列表');" +
        " say(await call('import',-1,f));" +
        "});" +
        "$('end').onclick=()=>run(async()=>{say(await call('end'));key='';$('controls').hidden=$('filters').hidden=$('end').hidden=true});" +
        "if(location.hash){const code=location.hash.slice(1);history.replaceState(null,'','/');join(code)}" +
        "</script></html>";
}
