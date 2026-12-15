package app.kankantv.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import org.json.JSONArray;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import static app.kankantv.player.PlayerStyle.dp;

/** Temporary TV controller. The browser gets only display labels and list indices. */
final class TvPairing {
    interface Listener {
        ChannelGuide.Channel resolve(ChannelGuide.Channel item);
        void onSelect(ChannelGuide.Channel item);
        void onFavoritesChanged();
        void onImported();
        default void onStateChanged() {}
        /** Present a confirmation on the television. Never save or play on receipt. */
        default void onPersonalLink(String name,String url,boolean subscription) {}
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
        tip("请将电视连到 Wi-Fi 或有线局域网");
    }

    void close() {
        closeExcept(null);
    }

    private void closeExcept(Socket replying) {
        Session s = current;
        if (s == null) return;
        current = null;
        ui.removeCallbacks(s.expire);
        if (s.dialog != null) s.dialog.dismiss();
        if (s.confirm != null) s.confirm.dismiss();
        // The accepted link consumes the pairing. Let only the submitting
        // worker finish its fixed acknowledgement after the session is gone.
        if (replying == null) s.clients.shutdownNow();
        else s.clients.shutdown();
        quietly(s.server);
        for (Socket client : s.sockets) if (client != replying) quietly(client);
        listener.onStateChanged();
    }

    private void tip(String message) { Toast.makeText(activity, message, Toast.LENGTH_SHORT).show(); }

    private static void quietly(Closeable target) {
        try { if (target != null) target.close(); } catch (IOException ignored) {}
    }

    private static TextView pairingText(Activity a, String text, int size, int color) {
        TextView view = new TextView(a);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        view.setLineSpacing(dp(a, 2), 1f);
        return view;
    }

    // Only the contents scroll on short displays. The remote can always reach End.
    static AlertDialog showPairing(Activity a, Bitmap bitmap, String host, String pin,
            DialogInterface.OnClickListener end, DialogInterface.OnCancelListener cancel) {
        int width = a.getResources().getConfiguration().screenWidthDp;
        int height = a.getResources().getConfiguration().screenHeightDp;
        boolean side = width >= 520 && width > height;
        boolean easy = a instanceof LiveActivity && ((LiveActivity)a).simple;
        ScrollView scroll = new ScrollView(a);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(side ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER);
        int pad = dp(a, side ? 20 : 16);
        body.setPadding(pad, pad, pad, dp(a, 8));
        scroll.addView(body, -1, -2);
        LinearLayout details = new LinearLayout(a);
        details.setOrientation(LinearLayout.VERTICAL);
        details.setGravity(Gravity.CENTER);
        TextView title = pairingText(a, "手机遥控", easy ? 26 : 22, PlayerStyle.PEARL);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        title.setPadding(0, 0, 0, dp(a, side ? 8 : 14));
        (side ? details : body).addView(title, -1, -2);

        int edge = dp(a, side ? Math.max(144, Math.min(224, height - 156)) : Math.min(200, width - 80));
        ImageView qr = new ImageView(a);
        BitmapDrawable image = new BitmapDrawable(a.getResources(), bitmap);
        image.setFilterBitmap(false);
        qr.setImageDrawable(image);
        qr.setBackground(PlayerStyle.round(a, Color.WHITE, 18));
        qr.setClipToOutline(true);
        int border = dp(a, 6);
        qr.setPadding(border, border, border, border);
        qr.setContentDescription("手机遥控配对二维码");
        body.addView(qr, edge, edge);

        details.setPadding(side ? dp(a, 20) : 0, side ? 0 : dp(a, 14), 0, 0);
        details.addView(pairingText(a, "手机连到同一网络后扫码", easy ? 20 : 17, PlayerStyle.PEARL), -1, -2);
        TextView hint = pairingText(a, "也可在手机浏览器打开下方地址，输入配对码", easy ? 17 : 14, PlayerStyle.MUTED);
        hint.setPadding(0, dp(a, 9), 0, dp(a, 4));
        details.addView(hint, -1, -2);
        TextView address = pairingText(a, "http://" + host, easy ? 19 : 16, PlayerStyle.ACCENT);
        address.setTextDirection(View.TEXT_DIRECTION_LTR);
        details.addView(address, -1, -2);
        TextView code = pairingText(a, pin, easy ? 34 : 30, PlayerStyle.PEARL);
        code.setTextDirection(View.TEXT_DIRECTION_LTR);
        code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        code.setLetterSpacing(.12f);
        code.setPadding(0, dp(a, 4), 0, dp(a, 7));
        code.setContentDescription("配对码 " + pin.replace("", " ").trim());
        details.addView(code, -1, -2);
        TextView safety = pairingText(a, "仅限可信局域网，HTTP 明文传输。5 分钟后自动结束。", easy ? 16 : 14, PlayerStyle.MUTED);
        details.addView(safety, -1, -2);
        body.addView(details, new LinearLayout.LayoutParams(side ? 0 : -1, -2, side ? 1f : 0f));
        AlertDialog dialog = new AlertDialog.Builder(a).setView(scroll)
                .setNegativeButton("结束遥控", end).setOnCancelListener(cancel).create();
        dialog.setOwnerActivity(a);
        PlaybackWindow.show(dialog);
        if (dialog.getWindow() != null) dialog.getWindow().setLayout(
                Math.min(a.getResources().getDisplayMetrics().widthPixels, dp(a, side ? 672 : 404)), -2);
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocusFromTouch();
        return dialog;
    }

    private final class Session implements Runnable {
        final Network network;
        final LinkAddress link;
        final Gate gate = new Gate(SystemClock.elapsedRealtime());
        final Set<Socket> sockets = java.util.Collections.newSetFromMap(new ConcurrentHashMap<Socket,Boolean>());
        final ThreadPoolExecutor clients = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(4));
        final Runnable expire = () -> {
            if (current == this) {
                close();
                tip("手机遥控已结束");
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
                    if (current == this) { close(); tip("手机遥控未能启动，请检查局域网连接"); }
                });
            } finally { ui.post(expire); }
        }

        void present(Bitmap bitmap) {
            dialog = showPairing(activity, bitmap, host, gate.pin, (d,w) -> close(),
                    d -> { if (current == this) close(); });
        }

        void handle(Socket socket) throws Exception {
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            Request r = Request.parse(in, host);
            if (r.path.equals("/")) { reply(out, 200, page(activity), true); return; }
            if (!active()) return;
            if (r.path.equals("/pair")) {
                String token = gate.exchange(r.ticket, SystemClock.elapsedRealtime());
                reply(out, token == null ? 403 : 200, token == null ? "配对码无效或已使用" : token, false);
                if (gate.locked()) ui.post(expire);
                if (token != null) ui.post(() -> {
                    if (active()) {
                        if (dialog != null) dialog.dismiss();
                        tip("手机已连接，可在设置中结束遥控");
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
                            .put(ChannelGuide.favorite(activity, ch)).put(ch.number));
                }
                reply(out, 200, rows.toString(), false);
                return;
            }
            if (r.isPersonal()) {
                PersonalLink link;
                try { link = PersonalLink.read(in,r.size); }
                catch (IOException bad) {
                    reply(out,400,"请检查名称和公网 HTTP 或 HTTPS 地址",false);
                    return;
                }
                FutureTask<Boolean> offer = new FutureTask<>(() -> {
                    if (!active() || confirm != null || Node.busy ||
                            activity.isFinishing() || activity.isDestroyed()) return false;
                    closeExcept(socket);
                    listener.onPersonalLink(link.name,link.url,r.path.equals("/subscription"));
                    return true;
                });
                ui.post(offer);
                try {
                    boolean handedOff=offer.get(3,TimeUnit.SECONDS);
                    reply(out,handedOff?200:409,handedOff?"已发送，请在电视上确认。本次配对已结束。":"请先在电视上完成当前操作",false);
                } finally { offer.cancel(false); }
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
                // A phone row references the original snapshot, never the same
                // index in a newer playlist. Recheck both identity and visibility.
                ChannelGuide.Channel visible = listener.resolve(selected);
                if (visible == null) return "列表已更新，请重新连接电视";
                if (r.path.equals("/select")) {
                    listener.onSelect(visible);
                    return "已选择 " + label(visible.name);
                }
                boolean add = r.path.equals("/save");
                if (ChannelGuide.favorite(activity, visible) != add) {
                    ChannelGuide.toggleFavorite(activity, visible);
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
                    .setMessage("共 " + count + " 条线路。确认后替换原有导入列表，已保存的订阅不受影响。播放中会在换台时使用新列表。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确认导入", (d,w) -> {
                        if (!active() || Node.busy) { tip("会话已结束或检测仍在进行"); return; }
                        try {
                            Lists.saveExtra(activity, data);
                            close();
                            listener.onImported();
                        } catch (IOException e) { tip("导入失败，原列表已保留"); }
                    }).create();
            PlaybackWindow.show(confirm);
            confirm.setOnDismissListener(d -> confirm = null);
            return "请在电视上确认导入。成功后会话自动结束";
        }
    }

    static String label(String text) {
        if (text.contains("://")) return "未命名";
        return text.length() <= 100 ? text : text.substring(0,100);
    }

    // A bounded UTF-8 request body keeps the URL out of paths and response text.
    // Only syntax is checked here. Nothing is resolved, downloaded or stored.
    static final class PersonalLink {
        static final int MAX_BYTES=8192;
        final String name,url;
        private PersonalLink(String name,String url){this.name=name;this.url=url;}
        static PersonalLink read(InputStream stream,int count) throws IOException {
            if(count<=0||count>MAX_BYTES)throw new IOException();
            byte[] data=new byte[count];
            new DataInputStream(stream).readFully(data);
            String body=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            int split=body.indexOf('\n');
            if(split<1||split!=body.lastIndexOf('\n'))throw new IOException();
            for(int i=0;i<body.length();i++){
                char ch=body.charAt(i);
                if(i!=split&&(Character.isISOControl(ch)||Character.getType(ch)==Character.FORMAT||
                        ch=='\u2028'||ch=='\u2029'))throw new IOException();
            }
            String name=body.substring(0,split).trim(),url=body.substring(split+1).trim();
            if(name.isEmpty()||name.length()>60||name.contains("://")||
                    url.length()>2048||!Catalog.isPublicUrl(url))throw new IOException();
            return new PersonalLink(name,url);
        }
    }

    static final class Request {
        final String path, ticket;
        final int size, index;
        Request(String path, String ticket, int size, int index) {
            this.path = path; this.ticket = ticket; this.size = size; this.index = index;
        }
        boolean isPersonal(){return personal(path);}
        private static boolean personal(String path){return path.equals("/link")||path.equals("/subscription");}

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
            if (!personal(route)&&!route.matches("/(pair|list|select|save|remove|import|end)")) throw new IOException();
            int size, index;
            try {
                size = Integer.parseInt(h.containsKey("content-length") ? h.get("content-length") : "0");
                index = Integer.parseInt(h.containsKey("x-index") ? h.get("x-index") : "-1");
            } catch (NumberFormatException e) { throw new IOException(); }
            int max=route.equals("/import")?LIMIT:personal(route)?PersonalLink.MAX_BYTES:0;
            if (max>0 ? size<=0 || size>max : size!=0) throw new IOException();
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

    static Bitmap qrCode(String url) throws Exception {
        BitMatrix matrix = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 420, 420);
        int w = matrix.getWidth();
        int[] pixels = new int[w*w];
        for (int y=0; y<w; y++) for (int x=0; x<w; x++)
            pixels[y*w+x] = matrix.get(x,y) ? Color.BLACK : Color.WHITE;
        return Bitmap.createBitmap(pixels, w,w, Bitmap.Config.ARGB_8888);
    }

    static String page(android.content.Context context) {
        return PAGE.replace("{{APP_NAME}}",LauncherIcon.appName(context));
    }

    static final String PAGE =
        "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
        "<title>{{APP_NAME}} · 手机遥控</title>" +
        "<style>" +
        "*{box-sizing:border-box}:root{color-scheme:dark;--paper:#fafaff;--ink:#14151c;--dim:#bfc1ce;--blue:#93c5ff;--card:#22242f}" +
        "body{margin:auto;max-width:620px;color:var(--paper);background:#090a0f;font:16px/1.5 system-ui,sans-serif;padding:0 16px 32px}" +
        "h1{font-size:22px;line-height:1.35;margin:0}small{display:block;color:var(--dim);margin:6px 0 12px;font-size:14px}" +
        "header{position:sticky;top:0;z-index:1;background:#090a0ff5;backdrop-filter:blur(22px);padding:20px 0 10px}" +
        "section,article,summary,.heading{display:flex;align-items:center;gap:8px}.heading{justify-content:space-between}" +
        "input,button,summary{border:0;border-radius:20px;background:var(--card);color:inherit;padding:12px 16px;font:inherit;min-height:48px}" +
        "input{flex:1;min-width:0}input::placeholder{color:var(--dim)}button{cursor:pointer;background:var(--paper);color:var(--ink);font-weight:600;border-radius:24px}" +
        "input:focus-visible,button:focus-visible,summary:focus-visible{outline:2px solid var(--blue);outline-offset:2px}button:active{background:#d8dceb;color:var(--ink)}" +
        "#login label{display:block;margin-bottom:6px;font-weight:600}#pin{letter-spacing:.16em;font-size:20px;font-variant-numeric:tabular-nums;text-align:center;padding:9px}" +
        "#pin::placeholder{font-size:16px;letter-spacing:normal}#join{padding:12px 24px}" +
        "article{background:var(--card);padding:4px 8px;border-radius:20px;margin:8px 0}" +
        "article button{background:transparent;color:var(--paper)}article button:first-child{text-align:left;flex:1;min-width:0;overflow-wrap:anywhere}" +
        "article button:last-child{color:var(--blue);font-size:15px;padding:0 10px}article button[aria-pressed=true]{color:#ff7381}" +
        "article small{font-weight:400;margin:3px 0 0}#msg{color:var(--blue);font-size:15px;padding:8px 0 0;overflow-wrap:anywhere}#msg:empty{display:none}" +
        "#end,#saved{background:#363945;color:var(--paper);font-size:15px;flex-shrink:0}#end{padding:10px 12px}" +
        "details{margin:8px 0}summary{font-weight:500;cursor:pointer;list-style:none}summary::-webkit-details-marker{display:none}input[type=file]{width:100%;margin-bottom:6px}" +
        "#links label{display:block;font-size:15px;margin-top:10px;color:var(--dim)}" +
        "#links input{display:block;width:100%;margin:5px 0}#links section{margin-top:14px;flex-wrap:wrap}" +
        "#links button{flex:1 1 138px;padding:10px 8px}#links button+button{background:#363945;color:var(--paper)}" +
        "summary:after{content:'';flex-shrink:0;width:7px;height:7px;border-right:2px solid var(--dim);border-bottom:2px solid var(--dim);transform:rotate(45deg);margin:0 3px 3px auto}" +
        "details[open]>summary:after{transform:rotate(225deg);margin-bottom:0}" +
        "@media(max-width:374px){body{padding:0 12px 24px}h1{font-size:19px}#end,#saved,#join{padding:10px 12px}article button:first-child{padding:10px 6px}}" +
        "@media(max-height:520px){header{position:static;padding-top:10px}}[hidden]{display:none!important}" +
        "</style>" +
        "<header><div class=\"heading\"><h1>{{APP_NAME}} · 手机遥控</h1><button id=\"end\" hidden>结束遥控</button></div>" +
        "<small>手机和电视需连接同一网络，5 分钟后自动结束。</small>" +
        "<div id=\"login\"><label for=\"pin\">电视上的六位配对码</label><section><input id=\"pin\" placeholder=\"输入配对码\" inputmode=\"numeric\" maxlength=\"6\" autocomplete=\"off\"><button id=\"join\">连接</button></section></div>" +
        "<section id=\"filters\" hidden><input id=\"search\" type=\"search\" aria-label=\"搜索频道或分组\" placeholder=\"搜频道或分组\"><button id=\"saved\">仅看收藏</button></section>" +
        "<div role=\"status\" id=\"msg\"></div></header>" +
        "<div id=\"controls\" hidden>" +
        "<details id=\"links\"><summary>添加直播链接或 M3U 订阅</summary>" +
        "<small>仅在可信局域网使用。HTTP 明文传输，请勿发送带账号、密钥或令牌的链接。发送后结束配对，电视确认后才会添加。</small>" +
        "<label for=\"linkName\">名称</label><input id=\"linkName\" placeholder=\"频道或订阅名称\" autocomplete=\"off\" maxlength=\"60\" required>" +
        "<label for=\"linkUrl\">地址</label><input id=\"linkUrl\" type=\"url\" inputmode=\"url\" autocomplete=\"off\" autocapitalize=\"none\" spellcheck=\"false\" placeholder=\"公网 HTTP 或 HTTPS 地址\" maxlength=\"2048\" required>" +
        "<section><button id=\"liveLink\">发送直播链接</button><button id=\"subscription\">发送 M3U 订阅</button></section></details>" +
        "<details><summary>发送自有 M3U 至电视</summary><small>仅发送有权使用的列表，限 1 MiB。局域网 HTTP 明文传输，勿发送敏感链接。电视确认后替换原有导入列表，保留其他订阅。</small>" +
        "<input id=\"file\" aria-label=\"选择 M3U 播放列表\" type=\"file\" accept=\".m3u,.m3u8\"><button id=\"send\">发送并等待电视确认</button></details>" +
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
        " data.forEach(([name,group,star,number],i)=>{" +
        "  if((favorites&&!star)||(!(name+' '+group).toLowerCase().includes(term)&&!(number>0&&Number(term)===number)))return;" +
        "  const row=document.createElement('article'),watch=document.createElement('button'),sub=document.createElement('small'),save=document.createElement('button');" +
        "  watch.textContent=(number>0?number+'  ':'')+name;sub.textContent=group;watch.appendChild(sub);" +
        "  watch.onclick=()=>run(async()=>say(await call('select',i)));" +
        "  save.textContent=star?'已收藏':'收藏';save.setAttribute('aria-pressed',String(star));save.setAttribute('aria-label',(star?'取消收藏':'收藏')+name);" +
        "  save.onclick=()=>run(async()=>{const result=await call(star?'remove':'save',i);say(result);if(result==='已收藏'||result==='已取消收藏'){data[i][2]=!star;draw()}});" +
        "  row.append(watch,save);list.append(row);" +
        " });" +
        " if(!list.childElementCount)list.textContent=data.length?'暂无匹配频道':'电视还没有频道，可以发送链接或列表';" +
        "}" +
        "function join(code){" +
        " if(!code)return say('请输入配对码');" +
        " run(async()=>{" +
        "  key=code;key=await call('pair');data=JSON.parse(await call('list'));" +
        "  $('login').hidden=true;$('filters').hidden=$('controls').hidden=$('end').hidden=false;" +
        "  $('links').open=!data.length;draw();say(data.length?'已连接，点频道即可在电视上播放':'已连接，请选择要添加的内容');" +
        " });" +
        "}" +
        "$('join').onclick=()=>join($('pin').value.trim());" +
        "$('search').oninput=draw;" +
        "$('saved').onclick=()=>{favorites=!favorites;$('saved').textContent=favorites?'全部频道':'仅看收藏';draw()};" +
        "$('send').onclick=()=>run(async()=>{" +
        " const f=$('file').files[0];if(!f||!f.size||f.size>1048576)return say('请选择不超过 1 MiB 的列表');" +
        " say(await call('import',-1,f));" +
        "});" +
        "function clearLink(){$('linkName').value=$('linkUrl').value=''}" +
        "function finish(){clearLink();key='';data=[];$('pin').value='';$('controls').hidden=$('filters').hidden=$('end').hidden=true}" +
        "function forward(path){run(async()=>{" +
        " const name=$('linkName').value.trim(), url=$('linkUrl').value.trim();" +
        " if(!name||name.length>60)return say('请输入 1 至 60 字的名称');" +
        " if(!url||url.length>2048||!$('linkUrl').validity.valid||!/^https?:/i.test(url))return say('请输入有效的 HTTP 或 HTTPS 地址');" +
        " const message=await call(path,-1,name+'\\n'+url);finish();say(message);" +
        "})}" +
        "$('liveLink').onclick=()=>forward('link');$('subscription').onclick=()=>forward('subscription');" +
        "window.addEventListener('pagehide',clearLink);" +
        "$('end').onclick=()=>run(async()=>{say(await call('end'));finish()});" +
        "if(location.hash){const code=location.hash.slice(1);history.replaceState(null,'','/');join(code)}" +
        "</script></html>";
}
