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
    TextView headline, connection, bind, auto, last, summary, source, good, tried, total;
    TextView syncStatus, syncNow, full, pickProfile, findRegion, localInfo, communityMode;
    boolean tv;
    int localCount, nationalCount;
    String selection;
    int lastCount=-1, lastDone=-1, countOk;
    long lastEnd=-1;
    void reload() {
        lastCount=-1;
        entries=Node.load(this);
        localCount=Lists.local(this).size();
        nationalCount=Lists.one(this,"cn").size();
        selection=Node.profile(this);
        loadedAt=prefs.getLong("updated",0);
    }
    ProgressBar progress;
    boolean loading, systemPage;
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
        t.setMinHeight(dp(tv?40:50)); round(t,fill,15); pad(t,9,tv?8:12);
        t.setId(View.generateViewId()); t.setFocusable(true); t.setOnClickListener(l);
        t.setOnFocusChangeListener((view,focused)->{
            if(focused) {
                round(t,0xffffcd67,15); t.setTextColor(0xff17332d);
                ((GradientDrawable)t.getBackground()).setStroke(dp(3),0xff8f5300);
                t.requestRectangleOnScreen(new Rect(0,-dp(8),t.getWidth(),t.getHeight()+dp(8)),true);
            } else {round(t,fill,15);t.setTextColor(fg);}
        });
        return t;
    }
    LinearLayout card(LinearLayout p,int color) {
        space(p,tv?10:14); LinearLayout l=box(p,false); pad(l,18,tv?12:18); round(l,color,22); return l;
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
        prefs=Node.prefs(this); tv=Node.tv(this); reload();
        MonitorJob.migrate(this);
        ScrollView scroll=new ScrollView(this);
        scroll.setBackgroundColor(BG); scroll.setFillViewport(true);
        if(Build.VERSION.SDK_INT>=35) {
            scroll.setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets i=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                v.setPadding(i.left,i.top,i.right,i.bottom); return insets;
            });
        }
        LinearLayout page=box(null,false); page.setGravity(Gravity.TOP); pad(page,tv?36:18,tv?20:24);
        scroll.addView(page,-1,-2);
        LinearLayout title=box(page,true);
        ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.icon);
        title.addView(logo,dp(40),dp(40));round(logo,INK,12);logo.setClipToOutline(true);
        TextView heading=label(title,"看看检测",23,INK,true);flex(heading);pad(heading,10,0);
        TextView back=action(title,"返回直播",WHITE,GREEN,v->onBackPressed());
        back.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        LinearLayout left=page,right=page;
        if(tv) {
            LinearLayout cols=box(page,true); cols.setGravity(Gravity.TOP);
            left=box(cols,false); flex(left);
            cols.addView(new Space(this),dp(16),1);right=box(cols,false);flex(right);
        }
        LinearLayout panel=card(left,INK);
        connection=label(panel,"",13,MINT,true);
        space(panel,14); headline=label(panel,"",20,WHITE,true); headline.setMaxLines(2);
        space(panel,18);
        LinearLayout stats=box(panel,true);
        total=metric(stats,"全部地址");tried=metric(stats,"已测地址");good=metric(stats,"最近可达");
        space(panel,12);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(MINT));
        progress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff426860));
        panel.addView(progress,-1,dp(10));
        space(panel,8); last=label(panel,"",12,0xffc2dcd7,false);space(panel,16);
        full=action(panel,"检测全部",MINT,INK,v->runBatch());
        LinearLayout list=card(right,WHITE);
        label(list,"检测范围",17,INK,true);space(list,8);
        pickProfile=action(list,"",BG,GREEN,v->selectProfile());
        space(list,8);
        localInfo=label(list,"",13,MUTED,false);
        space(list,6);
        source=label(list,"",13,MUTED,false);space(list,10);
        LinearLayout tools=box(list,true);
        flex(action(tools,"刷新订阅",BG,GREEN,v->fetchList(null)));
        tools.addView(new Space(this),dp(10),1);
        flex(action(tools,"导入本省 M3U",BG,GREEN,v->pick(3)));
        LinearLayout controls=card(right,WHITE);
        label(controls,"当前网络",17,INK,true); space(controls,7);
        summary=label(controls,"",13,MUTED,false);space(controls,9);
        LinearLayout loc=box(controls,true);
        findRegion=action(loc,"识别省份",BG,GREEN,v->detectRegion());flex(findRegion);
        loc.addView(new Space(this),dp(10),1);
        flex(action(loc,"手动选择",BG,GREEN,v->locationDialog(Node.region(this),Node.carrier(this))));
        space(controls,9);
        bind=action(controls,"",BG,GREEN,v->chooseWifi());
        space(controls,8);
        auto=action(controls,"",BG,GREEN,v->toggleAuto());
        space(controls,8);
        label(controls,tv?"电视前台检测支持有线和 Wi-Fi。切到后台时停止，已测进度会保留。":"每天全测一轮，仅限充电并连接指定 Wi-Fi 时。系统中断后续测。",12,MUTED,false);
        space(left,12);
        LinearLayout reports=box(left,true);
        flex(action(reports,"检测报告",GREEN,WHITE,v->report()));
        reports.addView(new Space(this),dp(10),1);
        flex(action(reports,"导出优选列表",WHITE,GREEN,v->{
            if(Node.report(this,entries).length()==0){toast("请先完成一次检测");return;}
            new AlertDialog.Builder(this).setTitle("保存 M3U 播放列表")
              .setMessage("同一频道内优先排列最近 7 天检测成功的地址，保留其他候选项。文件内含原始链接，请仅供家庭自用。")
              .setPositiveButton("选择位置",(d,w)->pick(5)).setNegativeButton("取消",null).show();
        }));
        LinearLayout cloud=card(left,WHITE);
        label(cloud,"检测结果同步",17,INK,true);
        space(cloud,7);
        syncStatus=label(cloud,"",13,MUTED,false);
        space(cloud,10);
        LinearLayout syncTools=box(cloud,true);
        syncNow=action(syncTools,"一键上传",GREEN,WHITE,v->sendReport());flex(syncNow);
        syncTools.addView(new Space(this),dp(10),1);
        flex(action(syncTools,"家庭设置",BG,GREEN,v->syncSettings()));
        space(cloud,8);
        communityMode=action(cloud,"",BG,GREEN,v->{
            if(blocked())return;
            AutoReports.clear(this);
            prefs.edit().putBoolean("communityOnly",!prefs.getBoolean("communityOnly",false))
                .remove(ReportSync.TIME).apply();refresh();
        });
        space(tv?right:left,12);
        label(tv?right:left,"只检查有权使用的链接。HTTP 200 / 206 表示可达，不保证能播放。",12,MUTED,false);
        setContentView(scroll);
        refresh();
        if(tv){
            full.setFocusableInTouchMode(true);
            full.setNextFocusRightId(pickProfile.getId());
            full.post(()->full.requestFocus());
        }
    }
    @Override public void onBackPressed(){
        if(Node.busy && Node.manual){
            new AlertDialog.Builder(this).setMessage("停止当前检测并保留已完成的结果？")
              .setPositiveButton("停止",(d,w)->Node.cancel()).setNegativeButton("继续检测",null).show();
        } else super.onBackPressed();
    }
    @Override protected void onResume() { super.onResume();systemPage=false;timer.removeCallbacks(pulse);pulse.run(); }
    @Override protected void onPause() { timer.removeCallbacks(pulse);super.onPause(); }
    @Override protected void onStop() {
        if(Node.busy && Node.manual && !isChangingConfigurations()) Node.cancel();
        super.onStop();
        // Keep the system document picker/permission flow, but never restore a
        // diagnostics page over the player after leaving the app.
        if(!isChangingConfigurations()&&!systemPage&&!isFinishing())finish();
    }
    private boolean blocked() {
        if(Node.busy || loading) { toast("请先等待当前任务结束");return true; }
        return false;
    }
    private void refresh() {
        if (loadedAt!=prefs.getLong("updated",0)) {
            reload();
        }
        full.setKeepScreenOn(Node.busy && Node.manual);
        String home=prefs.getString("home","");
        boolean ready=Node.atHome(this);
        boolean enabled=MonitorJob.scheduled(this);
        connection.setText(tv?(ready?"●  电视 · 网络已连接":"○  请连接 Wi-Fi 或网线"):(ready?"●  家庭 Wi-Fi 已连接":Node.wifi(this)==null?"○  等待 Wi-Fi":"○  家庭网络未确认")
                +"    ·    "+(Node.charging(this)?"充电中":"未充电"));
        headline.setText(loading?"正在读取列表":Node.busy?Node.status:tv?Lists.location(this):home.isEmpty()?"先绑定家里的 Wi-Fi":
            !ready?"等待连接指定网络":Lists.location(this));
        long end=prefs.getLong("ended.http",0);
        if(lastCount<0 || lastDone!=Node.current || lastEnd!=end) {
            lastEnd=end; lastDone=Node.current;
            JSONArray rows=Node.report(this,entries);
            lastCount=rows.length();
            countOk=0;
            for(int i=0;i<lastCount;i++) if(rows.optJSONObject(i).optBoolean("ok")) countOk++;
            total.setText(String.valueOf(entries.size())); tried.setText(String.valueOf(lastCount));
            good.setText(lastCount==0?"—":String.valueOf(countOk));
        }
        boolean running=Node.busy&&!Node.syncing&&Node.planned>0;
        progress.setMax(Math.max(1,running?Node.planned:entries.size()));
        progress.setProgress(running?Node.current:lastCount);
        last.setText(end==0?"6 路并发 · 检查状态码和响应时间":date(end)+"   "+prefs.getString("last.http",""));
        boolean family=ReportSync.privateMode(this);
        long attempt=prefs.getLong(ReportSync.TIME,0);
        String channel=family?"家庭专用 · 仅河南地址":prefs.getBoolean("communityAuto",false)?"社区投稿 · 自动":"社区投稿 · 手动";
        syncStatus.setText(channel+"\n"+(Node.syncing?"正在同步…":attempt>0?date(attempt)+"  "+prefs.getString(ReportSync.STATUS,""):"点击上传后发送最近 7 天的最新结果"));
        communityMode.setVisibility(prefs.contains(ReportSync.HOST) && Node.region(this).equals("41") && Node.carrier(this).equals("mobile") && ("hn".equals(selection)||"all".equals(selection)) ? View.VISIBLE : View.GONE);
        communityMode.setText(prefs.getBoolean("communityOnly",false)?"恢复家庭模式":"切换到社区投稿");
        syncNow.setEnabled(!Node.busy&&!loading);
        full.setEnabled(!Node.syncing&&!loading);
        int remaining=Node.remaining(this,entries);
        full.setText(Node.syncing?"正在上传…":Node.busy?"停止检测":!ready?(tv?"检查网络":home.isEmpty()?"绑定家庭 Wi-Fi":"检查家庭网络"):remaining>0?"继续全测  ·  余 "+remaining+" 条":"检测全部  ·  "+entries.size()+" 条");
        summary.setText(tv?"按当前宽带出口识别，结果可手动修正。":home.isEmpty()?"请先绑定 Wi-Fi。识别省份不需要 GPS 坐标。":"指定网络  ·  "+home);
        bind.setVisibility(tv||home.isEmpty()?View.GONE:View.VISIBLE);
        bind.setText("重新绑定网络");
        if(enabled && Build.VERSION.SDK_INT>=29 && !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
            summary.append(" · 后台位置权限已关闭");
        auto.setVisibility(tv?View.GONE:View.VISIBLE);
        auto.setText(enabled?"自动检测已开启  ·  点击关闭":"开启充电时自动检测");
        pickProfile.setText(("extra".equals(selection)?"扩展列表":"all".equals(selection)?"本省 + 全国":"cn".equals(selection)?"仅全国":"hn".equals(selection)?"仅河南":"仅本省")+"    ▾");
        localInfo.setText("本省 "+localCount+" 条    ·    全国 "+nationalCount+" 条    ·    选中 "+entries.size()+" 条");
        String hint=localCount==0?"本省暂无列表，可导入 M3U；全国列表可独立检测。":
            Lists.file(this,Lists.localId(this)).getBaseFile().exists()?"本省使用导入的列表":"本省使用河南订阅";
        if(prefs.getBoolean("stale.hn",false)||prefs.getBoolean("stale.cn",false))hint+=" · 刷新失败，沿用缓存";
        source.setText("extra".equals(selection)?"在直播页的来源菜单中重新导入扩展列表。":hint);
    }

    void sendReport() {
        if(blocked())return;
        if(!Node.atHome(this)){if(tv)toast("请连接有线网络或 Wi-Fi");else chooseWifi();return;}
        if(Node.report(this,entries).length()==0){toast("请先完成检测");return;}
        if(ReportSync.privateMode(this)||prefs.getBoolean("httpConsent",false)){upload();return;}
        new AlertDialog.Builder(this).setTitle("上传社区检测结果？")
            .setMessage("将向 node.example.org（日本大阪）发送近 7 天的地址摘要、地区、运营商、列表类型、时间、HTTP 状态码和响应耗时。服务可见出口 IP。不含原始地址、频道名、Wi-Fi 名称及设备标识。以后点击一键上传即可发送，不自动投稿。")
            .setPositiveButton("同意并上传",(d,w)->{prefs.edit().putBoolean("httpConsent",true).apply();upload();})
            .setNegativeButton("取消",null).show();
    }
    void upload() {
        if(!Node.start(this,true,true,()->{}))toast("请检查当前网络和检测状态");
        refresh();
    }

    void selected(String profile) {
        if(blocked())return;
        prefs.edit().putString("profile",profile).remove("last.http").remove("ended.http").remove(ReportSync.TIME).apply();
        reload();refresh();
    }
    void selectProfile() {
        if(blocked())return;
        String[] values={"all","cn","custom","hn"};
        new AlertDialog.Builder(this).setTitle("选择检测范围")
          .setSingleChoiceItems(new String[]{"本省 + 全国（合并去重）","仅全国","仅本省","仅河南"},Lists.index(values,selection),(d,i)->{
              d.dismiss();
              if(i==2 && localCount==0){toast("请先导入本省 M3U");return;}
              selected(values[i]);
          }).setNegativeButton("取消",null).show();
    }

    void detectRegion() {
        if(blocked())return;
        if(!Node.atHome(this)){if(tv)toast("请连接有线网络或 Wi-Fi");else chooseWifi();return;}
        loading=true;findRegion.setText("识别中…");
        new Thread(()->{
            String[] detected;
            try {detected=Lists.detect(this);}catch(Exception e){detected=new String[]{"00","unknown"};}
            final String[] guess=detected;
            runOnUiThread(()->{
                loading=false;findRegion.setText("识别省份");
                if(isFinishing()||isDestroyed())return;
                if("00".equals(guess[0])){toast("未能确定省份，请手动选择");locationDialog(Node.region(this),Node.carrier(this));}
                else locationDialog(guess[0],guess[1]);
            });
        },"KankanRegion").start();
    }

    void locationDialog(String code,String carrier) {
        if(blocked())return;
        LinearLayout fields=box(null,false);pad(fields,20,12);
        label(fields,"按实际宽带所在省份与运营商选择。检测会合并本省和全国列表，缺少本省列表时可自行导入。",14,MUTED,false);
        Spinner province=new Spinner(this), isp=new Spinner(this);
        province.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,Lists.names));
        isp.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,Lists.carrierNames));
        province.setSelection(Lists.index(Lists.codes,code));isp.setSelection(Lists.index(Lists.carriers,carrier));
        fields.addView(province,-1,dp(56));fields.addView(isp,-1,dp(56));
        new AlertDialog.Builder(this).setTitle("确认网络地区").setView(fields)
          .setPositiveButton("使用本省 + 全国",(d,w)->{
              if(blocked())return;
              prefs.edit().putString("region",Lists.codes[province.getSelectedItemPosition()])
                   .putString("carrier",Lists.carriers[isp.getSelectedItemPosition()]).putBoolean("located",true).apply();
              selected("all");
          }).setNegativeButton("取消",null).show();
    }

    boolean granted(String permission) { return checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED; }
    void settings() {
        systemPage=true;
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));
    }
    void chooseWifi() {
        if(blocked())return;
        if(Node.wifi(this)==null){toast("请连接当前宽带 Wi-Fi，并关闭 VPN");return;}
        if(!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            new AlertDialog.Builder(this).setTitle("识别家庭 Wi-Fi")
                .setMessage("Android 需要精确位置权限和系统位置开关才能读取 Wi-Fi 名称。本应用不获取定位坐标，也不会上传网络名称。")
                .setPositiveButton("继续",(d,w)->askPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION},1))
                .setNegativeButton("取消",null).show();return;
        }
        String ssid=Node.ssid(this);
        if(ssid.isEmpty()) {toast("无法读取 Wi-Fi 名称，请打开系统位置开关并确认已授权精确位置");return;}
        boolean reset=!ssid.equals(prefs.getString("home",""));
        new AlertDialog.Builder(this).setTitle("绑定 "+ssid+"？")
            .setMessage("只在同名 Wi-Fi 下检测。绑定后通过大阪服务按出口 IP 识别省份及运营商，不上传定位坐标。"+(reset?"更换网络会清空旧网络检测记录、同步设置并关闭自动任务。":""))
            .setPositiveButton("绑定",(d,w)->{
                if(!ssid.equals(Node.ssid(this))||blocked())return;
                if(reset) {
                    MonitorJob.schedule(this,false);
                    SharedPreferences.Editor ed=prefs.edit();
                    ReportSync.clear(ed);
                    AutoReports.clear(this);
                    ed.remove("communityAuto");
                    for(String k:prefs.getAll().keySet()) if(k.startsWith("r.")||k.startsWith("offset.")||k.startsWith("continue."))ed.remove(k);
                    ed.remove("ended.http").remove("offset").remove("region").remove("carrier").remove("located").remove("httpConsent").putString("profile","all").putString("home",ssid).apply();
                }
                reload();refresh();detectRegion();
            }).setNegativeButton("取消",null).show();
    }
    void askPermissions(String[] permissions,int code) {
        systemPage=true;requestPermissions(permissions,code);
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
        if(!Node.atHome(this)){if(tv)toast("请连接有线网络或 Wi-Fi");else chooseWifi();return;}
        if(!prefs.getBoolean("located",false)&&"all".equals(selection)){
            new AlertDialog.Builder(this).setTitle("先确认本地网络")
                .setMessage("可通过 node.example.org 根据出口 IP 识别省份及运营商，也可手动选择。未提供本省列表时仍能测全国。")
                .setPositiveButton("识别省份",(d,w)->detectRegion())
                .setNeutralButton("手动选择",(d,w)->locationDialog(Node.region(this),Node.carrier(this)))
                .setNegativeButton("取消",null).show();return;
        }
        if(entries.isEmpty()){toast("当前列表为空，请选择全国或导入本省 M3U");return;}
        int size=Node.plan(this,entries).size();
        new AlertDialog.Builder(this).setTitle("检查 "+size+" 条地址？")
            .setMessage("6 路并发，只检查 HTTP 响应，不播放视频。请保持应用在前台，只检测有权使用的内容。停止后保留已完成的结果。")
            .setPositiveButton("开始",(d,w)->{
                if(!Node.start(this,true,false,()->{}))toast("请确认当前网络可用");
                refresh();
            }).setNegativeButton("取消",null).show();
    }
    void toggleAuto() {
        if(MonitorJob.scheduled(this)){MonitorJob.schedule(this,false);if(Node.busy && !Node.manual)Node.cancel();refresh();return;}
        if(blocked())return;
        if(!Node.atHome(this)){chooseWifi();return;}
        if(!prefs.getBoolean("located",false)&&"all".equals(selection)){detectRegion();return;}
        if(Build.VERSION.SDK_INT>=29 && !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)){
            new AlertDialog.Builder(this).setTitle("后台识别家庭网络")
                .setMessage("自动检测需要在后台读取 Wi-Fi 名称。请在位置权限中选择“始终允许”，返回后再次开启。无需后台运行时可仅手动检测。")
                .setPositiveButton("设置",(d,w)->{
                    if(Build.VERSION.SDK_INT==29)askPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION},2);
                    else settings();
                }).setNegativeButton("取消",null).show();return;
        }
        new AlertDialog.Builder(this).setTitle("开启自动检测？")
            .setMessage("仅检测你有权使用的列表。每天全测一次，每轮只检查 HTTP 响应，不播放视频。手动刷新过的订阅每日尝试更新。授权自动回传后整轮结束时发送，否则仅在手动点击时发送。")
            .setPositiveButton("开启",(d,w)->{if(!MonitorJob.schedule(this,true))toast("系统未接受任务");refresh();})
            .setNegativeButton("取消",null).show();
    }
    void pick(int request) {
        boolean export=request!=3;
        Intent i=new Intent(export?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE); i.setType(request==5?"audio/x-mpegurl":export?"application/json":"*/*");
        if(export)i.putExtra(Intent.EXTRA_TITLE,request==5?"kankan-home.m3u":"kankan-report.json");
        try {systemPage=true;startActivityForResult(i,request);}catch(ActivityNotFoundException e){systemPage=false;toast("未找到系统文件管理器");}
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
        if(uri==null&&"extra".equals(selection)){toast("请在直播页的来源菜单重新导入扩展列表");return;}
        if(uri==null&&!Node.atHome(this)){toast("请先连接检测网络");return;}
        if(MonitorJob.scheduled(this)) {toast("更换播放列表前请先关闭自动检测");return;}
        if(uri!=null&&"00".equals(Node.region(this))) {toast("请先选择省份，再导入本省列表");locationDialog("00","unknown");return;}
        loading=true;refresh();
        String id=Lists.localId(this);
        boolean hn="41".equals(Node.region(this))||"hn".equals(selection);
        new Thread(()->{
            Map<String,byte[]> updates=new LinkedHashMap<>();
            StringBuilder detail=new StringBuilder();
            for(String key:uri!=null?new String[]{id}:hn?new String[]{"cn","hn"}:new String[]{"cn"}) {
                String name=key.equals("hn")?"河南":key.equals("cn")?"全国":"本省";
                try {
                    byte[] bytes=uri==null?Lists.download(this,key):Node.read(getContentResolver().openInputStream(uri));
                    detail.append(name+" "+Node.parse(bytes).size()+" 条\n");
                    updates.put(key,bytes);
                }catch(Exception e){detail.append(name+" 读取失败，保留原列表\n");}
            }
            runOnUiThread(()->{
                loading=false;refresh();
                if(isFinishing()||isDestroyed())return;
                if(updates.isEmpty()){toast(detail.toString());return;}
                new AlertDialog.Builder(this).setTitle("更新播放列表？")
                    .setMessage(detail.toString()+(uri==null?"已使用在线订阅。手机开启定时检测后每天尝试更新。":"导入文件将用作当前省份的本地列表。"))
                    .setPositiveButton("更新",(d,w)->{
                        try{
                            for(Map.Entry<String,byte[]> change:updates.entrySet())
                                Lists.save(this,change.getKey(),change.getValue(),false);
                        }catch(IOException e){toast("部分文件未能保存");}
                        reload();refresh();
                    }).setNegativeButton("取消",null).show();
            });
        },"KankanLists").start();
    }
    void syncSettings() {
        if(blocked())return;
        if(!Node.atHome(this)){toast("请先接入检测网络");return;}
        if(!prefs.contains(ReportSync.HOST)&&(!Node.region(this).equals("41")||!Node.carrier(this).equals("mobile"))) {
            toast("家庭设置仅用于河南移动专用节点。请直接使用一键上传。");return;
        }
        LinearLayout fields=box(null,false);
        pad(fields,22,8);
        label(fields,"仅供河南移动家庭节点使用。普通用户直接点一键上传，无需令牌。家庭模式每轮结束自动将河南列表近 7 天各地址最新的摘要、时间、HTTP 状态码和响应耗时发至指定服务器。数据可能传往境外。服务器可见出口 IP，不上传播放链接、频道名或 Wi-Fi 名称。",13,MUTED,false);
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
                AutoReports.clear(this);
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
            if(!token.matches("[!-~]{32,512}")){secret.setError("请填写专用写入令牌");return;}
            secret.setText("");
            dialog.dismiss();
            loading=true;
            new Thread(()->{
                try {
                    ReportSync.configure(this,address,token);
                    AutoReports.clear(this);
                    prefs.edit().remove("communityOnly").apply();
                    runOnUiThread(()->toast("已开启。可立即同步，或等待下一轮检测完成"));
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
                r.optInt("responseMs")+" ms   "+
                "通过 "+r.optInt("passes")+"/"+r.optInt("samples")+"   "+date(r.optLong("time"));
        }
        new AlertDialog.Builder(this).setTitle("链接状态 · 响应耗时")
           .setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_list_item_1,labels),null)
           .setPositiveButton("导出 JSON",(d,w)->pick(4)).setNegativeButton("关闭",null).show();
    }
}
