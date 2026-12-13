package app.kankantv.player;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
    static final int INK=0xff143c37, GREEN=0xff087861, MUTED=0xff536d68,
        BG=0xfff1f5f4, MINT=0xff89edc2, WHITE=Color.WHITE;
    final Handler timer = new Handler(Looper.getMainLooper());
    final Runnable pulse = new Runnable() {
        public void run() { refresh(); timer.postDelayed(this, Node.busy ? 650 : 3000); }
    };
    List<Catalog.Entry> entries;
    TextView headline, connection, start, bind, auto, last, summary, source, good, tried, total;
    TextView syncStatus, syncNow;
    ProgressBar progress;
    boolean loading;
    long loadedAt;
    SharedPreferences prefs;
    int dp(int v) { return Math.round(v*getResources().getDisplayMetrics().density); }
    void pad(View v,int x,int y) { v.setPadding(dp(x),dp(y),dp(x),dp(y)); }
    void round(View v,int color,int radius) {
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(color); bg.setCornerRadius(dp(radius)); v.setBackground(bg);
    }
    LinearLayout box(LinearLayout parent, boolean horizontal) {
        LinearLayout l=new LinearLayout(this);
        l.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        if(parent!=null) parent.addView(l,-1,-2);
        return l;
    }
    void space(LinearLayout p,int h) { p.addView(new Space(this),1,dp(h)); }
    TextView label(LinearLayout p,String s,int size,int color,boolean bold) {
        TextView t=new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color); t.setIncludeFontPadding(false);
        t.setLineSpacing(dp(2),1); if(bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        p.addView(t,-2,-2); return t;
    }
    void flex(View v) { v.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1)); }
    TextView action(LinearLayout p,String name,int fill,int fg,View.OnClickListener l) {
        TextView t=label(p,name,15,fg,true);
        t.setLayoutParams(new LinearLayout.LayoutParams(-1,-2)); t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(50)); round(t,fill,15); pad(t,9,12);
        t.setFocusable(true); t.setOnClickListener(l); return t;
    }
    LinearLayout card(LinearLayout p,int color) {
        space(p,14); LinearLayout l=box(p,false); pad(l,18,18); round(l,color,22); return l;
    }
    TextView metric(LinearLayout p,String desc) {
        LinearLayout col=box(p,false); flex(col);
        TextView number=label(col,"—",28,WHITE,true); space(col,3);
        label(col,desc,12,0xffb2d7ce,false); return number;
    }
    String date(long value) {
        return new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA).format(new Date(value));
    }
    void toast(String s) { Toast.makeText(this,s,Toast.LENGTH_LONG).show(); }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs=Node.prefs(this); entries=Node.load(this); loadedAt=prefs.getLong("updated",0);
        ScrollView scroll=new ScrollView(this);
        scroll.setBackgroundColor(BG); scroll.setFillViewport(true);
        if(Build.VERSION.SDK_INT>=35) {
            scroll.setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets i=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                v.setPadding(i.left,i.top,i.right,i.bottom); return insets;
            });
        }
        LinearLayout page=box(null,false); page.setGravity(Gravity.TOP); pad(page,18,24);
        scroll.addView(page,-1,-2);
        LinearLayout title=box(page,true);
        ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.icon);
        title.addView(logo,dp(40),dp(40));round(logo,INK,12);logo.setClipToOutline(true);
        TextView heading=label(title,"看看检测",23,INK,true);flex(heading);pad(heading,10,0);
        label(title,"KANKAN   /   01",11,GREEN,true);
        LinearLayout panel=card(page,INK);
        connection=label(panel,"",13,MINT,true);
        space(panel,14); headline=label(panel,"",20,WHITE,true); headline.setMaxLines(2);
        space(panel,18);
        LinearLayout stats=box(panel,true);
        total=metric(stats,"全部地址");tried=metric(stats,"已测地址");good=metric(stats,"最近可播");
        space(panel,12);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(MINT));
        progress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff426860));
        panel.addView(progress,-1,dp(10));
        space(panel,8); last=label(panel,"",12,0xffc2dcd7,false);space(panel,16);
        start=action(panel,"",MINT,INK,v->runBatch());
        LinearLayout controls=card(page,WHITE);
        label(controls,"家庭网络",17,INK,true); space(controls,7);
        summary=label(controls,"",13,MUTED,false);space(controls,9);
        bind=action(controls,"",BG,GREEN,v->chooseWifi());
        space(controls,9);
        auto=action(controls,"",BG,GREEN,v->toggleAuto());
        space(controls,8);
        label(controls,"自动检测约每 2 小时一批，仅在充电且连接指定 Wi-Fi 时运行。系统可能推迟任务。",12,MUTED,false);
        LinearLayout list=card(page,WHITE);
        label(list,"播放列表",17,INK,true);space(list,6);
        source=label(list,"",13,MUTED,false);space(list,12);
        LinearLayout tools=box(list,true);
        flex(action(tools,"刷新河南订阅",BG,GREEN,v->fetchList(null)));
        tools.addView(new Space(this),dp(10),1);
        flex(action(tools,"导入 M3U",BG,GREEN,v->pick(3)));
        space(page,14);
        action(page,"查看检测报告",GREEN,WHITE,v->report());
        space(page,10);
        action(page,"导出家庭优选列表",WHITE,GREEN,v->{
            if(Node.report(this,entries).length()==0){toast("请先完成一次试播");return;}
            new AlertDialog.Builder(this).setTitle("保存 M3U 播放列表")
              .setMessage("同一频道内优先排列最近 7 天试播成功的地址，保留其他候选项。文件内含原始链接，请仅供家庭自用。")
              .setPositiveButton("选择位置",(d,w)->pick(5)).setNegativeButton("取消",null).show();
        });
        LinearLayout cloud=card(page,WHITE);
        label(cloud,"检测结果同步",17,INK,true);
        space(cloud,7);
        syncStatus=label(cloud,"",13,MUTED,false);
        space(cloud,10);
        LinearLayout syncTools=box(cloud,true);
        flex(action(syncTools,"同步设置",BG,GREEN,v->syncSettings()));
        syncNow=action(syncTools,"立即同步",GREEN,WHITE,v->{
            if(blocked())return;
            if(!Node.start(this,true,true,()->{}))toast("请先连接已绑定的家庭 Wi-Fi");
            refresh();
        });
        flex(syncNow);
        ((LinearLayout.LayoutParams)syncNow.getLayoutParams()).leftMargin=dp(10);
        space(page,12);
        label(page,"仅试播你有权访问的内容。每批最多 20 条，每条最多取样 2 MiB。试播结果不代表实际收视率。",12,MUTED,false);
        setContentView(scroll);
    }
    @Override protected void onResume() { super.onResume();timer.removeCallbacks(pulse);pulse.run(); }
    @Override protected void onPause() { timer.removeCallbacks(pulse);super.onPause(); }
    @Override protected void onStop() {
        if(Node.busy && Node.manual && !isChangingConfigurations()) Node.cancel();
        super.onStop();
    }
    private boolean blocked() {
        if(Node.busy || loading) { toast("请先等待当前任务结束");return true; }
        return false;
    }
    private void refresh() {
        if (loadedAt!=prefs.getLong("updated",0)) {
            entries=Node.load(this);
            loadedAt=prefs.getLong("updated",0);
        }
        start.setKeepScreenOn(Node.busy && Node.manual);
        String home=prefs.getString("home","");
        boolean ready=Node.atHome(this);
        boolean enabled=MonitorJob.scheduled(this);
        connection.setText((ready?"●  家庭 Wi-Fi 已连接":Node.wifi(this)==null?"○  等待 Wi-Fi":"○  家庭网络未确认")
                +"    ·    "+(Node.charging(this)?"充电中":"未充电"));
        headline.setText(loading?"正在读取列表":Node.busy?Node.status:home.isEmpty()?"先绑定家里的 Wi-Fi":
            !ready?"等待连接指定网络":"准备就绪");
        JSONArray rows=Node.report(this,entries);
        int ok=0;
        for(int i=0;i<rows.length();i++) if(rows.optJSONObject(i).optBoolean("ok")) ok++;
        total.setText(String.valueOf(entries.size()));tried.setText(String.valueOf(rows.length()));
        good.setText(rows.length()==0?"—":String.valueOf(ok));
        progress.setMax(Math.max(1,entries.size()));progress.setProgress(rows.length());
        long end=prefs.getLong("ended",0);
        last.setText(end==0?"每次轮换频道，分批静音试播":date(end)+"   "+prefs.getString("last",""));
        boolean configured=prefs.contains(ReportSync.HOST);
        syncNow.setVisibility(configured ? View.VISIBLE : View.GONE);
        long attempt=prefs.getLong(ReportSync.TIME,0);
        syncStatus.setText(configured ? prefs.getString(ReportSync.HOST,"")+"\n"+
            (Node.syncing?"正在同步…":(attempt>0?date(attempt)+"  ":"")+prefs.getString(ReportSync.STATUS,"已开启"))
            :"未开启 · 检测结果仅保留在本机");
        start.setEnabled(!Node.syncing);
        start.setText(Node.syncing?"正在同步…":Node.busy?"停止本批检测":!ready?(home.isEmpty()?"绑定家庭 Wi-Fi":"检查家庭网络"):"立即检测下一批");
        summary.setText(home.isEmpty()?"绑定后只在同名 Wi-Fi 下运行，不使用手机流量。":"指定网络  ·  "+home);
        bind.setVisibility(home.isEmpty()?View.GONE:View.VISIBLE);
        bind.setText("重新绑定网络");
        boolean needsPermission=Build.VERSION.SDK_INT>=29 && !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION);
        if(enabled && needsPermission) summary.append(" · 后台位置权限已关闭");
        auto.setText(enabled?"自动检测已开启  ·  点击关闭":"开启充电时自动检测");
        long updated=prefs.getLong("updated",0);
        source.setText(prefs.getString("source","内置河南列表")+"    ·    "+(updated>0?date(updated):"可手动刷新") + (prefs.getBoolean("stale",false)?" · 刷新失败，沿用缓存":""));
    }
    boolean granted(String permission) { return checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED; }
    void settings() {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));
    }
    void chooseWifi() {
        if(blocked())return;
        if(Node.wifi(this)==null){toast("请先连接河南移动家庭 Wi-Fi，并关闭 VPN");return;}
        if(!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            new AlertDialog.Builder(this).setTitle("识别家庭 Wi-Fi")
                .setMessage("Android 需要精确位置权限和系统位置开关才能读取 Wi-Fi 名称。本应用不获取定位坐标，也不会上传网络名称。")
                .setPositiveButton("继续",(d,w)->requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION},1))
                .setNegativeButton("取消",null).show();return;
        }
        String ssid=Node.ssid(this);
        if(ssid.isEmpty()) {toast("无法读取 Wi-Fi 名称，请打开系统位置开关并确认已授权精确位置");return;}
        boolean reset=!ssid.equals(prefs.getString("home",""));
        new AlertDialog.Builder(this).setTitle("绑定 "+ssid+"？")
            .setMessage("只在同名 Wi-Fi 下试播。请确认这是你家的河南移动网络。"+(reset?"更换网络会清空旧网络检测记录、同步设置并关闭自动任务。":""))
            .setPositiveButton("绑定",(d,w)->{
                if(!ssid.equals(Node.ssid(this))||blocked())return;
                if(reset) {
                    MonitorJob.schedule(this,false);
                    SharedPreferences.Editor ed=prefs.edit();
                    ReportSync.clear(ed);
                    for(String k:prefs.getAll().keySet()) if(k.startsWith("r."))ed.remove(k);
                    ed.remove("ended").remove("offset").putString("home",ssid).apply();
                }
                refresh();
            }).setNegativeButton("取消",null).show();
    }
    public void onRequestPermissionsResult(int request,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==1) {
            if(granted(Manifest.permission.ACCESS_FINE_LOCATION)) chooseWifi();
            else new AlertDialog.Builder(this).setMessage("请在权限设置中允许精确位置，以识别 Wi-Fi 名称。")
                .setPositiveButton("应用设置",(d,w)->settings()).setNegativeButton("取消",null).show();
        } else if(request==2 && granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) toggleAuto();
    }
    void runBatch() {
        if(Node.busy){Node.cancel();return;}
        if(blocked())return;
        if(!Node.atHome(this)){chooseWifi();return;}
        new AlertDialog.Builder(this).setTitle("开始静音试播？")
            .setMessage("请确认你有权使用当前列表。每批最多取样 40 MiB，手动检测时请保持应用在前台。")
            .setPositiveButton("开始",(d,w)->{
                if(!Node.start(this,true,()->{}))toast("请确认已连接指定 Wi-Fi");
                refresh();
            }).setNegativeButton("取消",null).show();
    }
    void toggleAuto() {
        if(MonitorJob.scheduled(this)){MonitorJob.schedule(this,false);if(Node.busy && !Node.manual)Node.cancel();refresh();return;}
        if(blocked())return;
        if(!Node.atHome(this)){chooseWifi();return;}
        if(Build.VERSION.SDK_INT>=29 && !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)){
            new AlertDialog.Builder(this).setTitle("后台识别家庭网络")
                .setMessage("自动检测需要在后台读取 Wi-Fi 名称。请在位置权限中选择“始终允许”，返回后再次开启。无需后台运行时可仅手动检测。")
                .setPositiveButton("设置",(d,w)->{
                    if(Build.VERSION.SDK_INT==29)requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION},2);
                    else settings();
                }).setNegativeButton("取消",null).show();return;
        }
        new AlertDialog.Builder(this).setTitle("开启自动检测？")
            .setMessage("仅检测你有权使用的列表。每两小时一批，全天充电时约 480 MiB/天。手动刷新的河南订阅每天尝试更新，本地导入及内置列表不自动替换。已开启同步时，每批完成后会自动上传统计。")
            .setPositiveButton("开启",(d,w)->{if(!MonitorJob.schedule(this,true))toast("系统未接受任务");refresh();})
            .setNegativeButton("取消",null).show();
    }
    void pick(int request) {
        boolean export=request!=3;
        Intent i=new Intent(export?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE); i.setType(request==5?"audio/x-mpegurl":export?"application/json":"*/*");
        if(export)i.putExtra(Intent.EXTRA_TITLE,request==5?"kankan-home.m3u":"kankan-report.json");
        try {startActivityForResult(i,request);}catch(ActivityNotFoundException e){toast("未找到系统文件管理器");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK||data==null||data.getData()==null)return;
        if(request==3)fetchList(data.getData());
        if(request==4||request==5) {
            Uri uri=data.getData();
            new Thread(()->{
                try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")) {
                    String content=request==5?Node.ranked(this):Node.report(this,entries).toString(2);
                    out.write(content.getBytes(StandardCharsets.UTF_8));
                    runOnUiThread(()->toast(request==5?"优选列表已导出":"报告已导出"));
                }catch(Exception e){runOnUiThread(()->toast("导出失败"));}
            }).start();
        }
    }
    void fetchList(Uri uri) {
        if(blocked())return;
        if(uri==null&&!Node.atHome(this)){toast("请先连接已绑定的 Wi-Fi");return;}
        if(MonitorJob.scheduled(this)) {toast("更换播放列表前请先关闭自动检测");return;}
        loading=true;refresh();
        new Thread(()->{
            try{
                byte[] bytes=uri==null?Node.download(this):Node.read(getContentResolver().openInputStream(uri));
                List<Catalog.Entry> next=Node.parse(bytes);
                runOnUiThread(()->{
                    loading=false;
                    if(isFinishing()||isDestroyed())return;
                    new AlertDialog.Builder(this).setTitle("使用 "+next.size()+" 个地址？")
                      .setMessage("仅导入有权播放的内容。相同地址保留历史记录，轮询将从头开始。"+(uri==null?"开启自动检测后，每天尝试刷新河南订阅。":""))
                      .setPositiveButton("确认",(d,w)->{
                          try {Node.save(this,bytes,uri!=null);entries=next;refresh();}
                          catch(IOException e){toast("保存失败，原列表未改动");}
                      }).setNegativeButton("取消",null).show();refresh();
                });
            } catch(Exception e) {runOnUiThread(()->{loading=false;refresh();toast("读取失败，原列表未改动。可导入本地 M3U 文件。");});}
        }).start();
    }
    void syncSettings() {
        if(blocked())return;
        if(prefs.getString("home","").isEmpty()){toast("请先绑定家庭 Wi-Fi");return;}
        LinearLayout fields=box(null,false);
        pad(fields,22,8);
        label(fields,"开启后每批完成时，将近 7 天各地址最新的摘要、时间、试播结果、首帧耗时和分辨率发至指定服务器。数据可能传往境外。服务器可见出口 IP，不上传播放链接、频道名或 Wi-Fi 名称。",13,MUTED,false);
        EditText endpoint=new EditText(this);
        endpoint.setHint("https://你的域名");
        endpoint.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        endpoint.setText(prefs.getString(ReportSync.HOST,ReportSync.DEFAULT_ORIGIN));
        endpoint.setSingleLine();
        fields.addView(endpoint,-1,-2);
        EditText secret=new EditText(this);
        secret.setHint("专用写入令牌");
        secret.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secret.setSingleLine();
        secret.setSaveEnabled(false);
        secret.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        fields.addView(secret,-1,-2);
        ScrollView scroller=new ScrollView(this);
        scroller.addView(fields);
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle("同步设置")
            .setView(scroller).setPositiveButton("同意并开启",null).setNegativeButton("取消",null);
        if(prefs.contains(ReportSync.HOST))builder.setNeutralButton("关闭并清除",(d,w)->{
            synchronized(Node.class){
                if(blocked())return;
                SharedPreferences.Editor edit=prefs.edit();
                ReportSync.clear(edit);
                edit.apply();
            }
            refresh();
            toast("已清除本机同步配置，服务器历史不变");
        });
        AlertDialog dialog=builder.create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(blocked())return;
            String address=endpoint.getText().toString().trim();
            String token=secret.getText().toString().trim();
            try {ReportSync.origin(address);}
            catch(IllegalArgumentException e){endpoint.setError("请输入 HTTPS 根地址，不含路径和参数");return;}
            if(!token.matches("[!-~]{16,512}")){secret.setError("请填写专用写入令牌");return;}
            secret.setText("");
            dialog.dismiss();
            loading=true;
            new Thread(()->{
                try {
                    ReportSync.configure(this,address,token);
                    runOnUiThread(()->toast("已开启。可立即同步，或等待下一批检测完成"));
                } catch (Exception e) {
                    runOnUiThread(()->toast("保存失败，请确认设备密钥库可用且没有正在进行的任务"));
                } finally {runOnUiThread(()->{loading=false; refresh();});}
            },"KankanSettings").start();
        });
    }
    void report() {
        JSONArray data=Node.report(this,entries);
        if(data.length()==0){toast("完成第一条检测后即可查看报告");return;}
        List<JSONObject> rows=new ArrayList<>();
        for(int i=0;i<data.length();i++)rows.add(data.optJSONObject(i));
        rows.sort((x,y)->Long.compare(y.optLong("time"),x.optLong("time")));
        String[] labels=new String[rows.size()];
        for(int i=0;i<labels.length;i++){
            JSONObject r=rows.get(i);
            labels[i]=r.optString("channel")+"  ·  "+r.optString("reason")+"\n"+
                (r.optBoolean("ok")?r.optInt("width")+"×"+r.optInt("height")+"   "+r.optInt("firstMs")+" ms   ":"")+
                "通过 "+r.optInt("passes")+"/"+r.optInt("samples")+"   "+date(r.optLong("time"));
        }
        new AlertDialog.Builder(this).setTitle("试播记录 · 耗时含取样")
           .setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_list_item_1,labels),null)
           .setPositiveButton("导出 JSON",(d,w)->pick(4)).setNegativeButton("关闭",null).show();
    }
}
