package app.kankantv.player;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final int BG=PlayerStyle.BG,SURFACE=PlayerStyle.SURFACE;
    private static final int WHITE=PlayerStyle.PEARL,MUTED=PlayerStyle.MUTED,BLUE=PlayerStyle.ACCENT;
    private boolean compact, easy;
    final Handler timer = new Handler(Looper.getMainLooper());
    final Runnable pulse = new Runnable() {
        public void run() { refresh(); timer.postDelayed(this, Node.busy ? 650 : 3000); }
    };
    List<Catalog.Entry> entries;
    TextView headline, connection, auto, last, summary, source, good, tried, total;
    TextView syncStatus, full, pickProfile, findRegion, localInfo;
    Switch syncToggle;
    boolean tv;
    int localCount, nationalCount,regionalOnly;
    String selection, shownScope;
    int lastCount=-1, lastDone=-1, countOk;
    long lastEnd=-1;
    void reload() {
        lastCount=-1;
        entries=Node.load(this);
        localCount=Lists.local(this).size();
        regionalOnly=Math.max(0,Lists.localPlayback(this).size()-localCount);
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
    GradientDrawable rounded(int color,int radius) {
        return PlayerStyle.round(this,color,radius);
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
        t.setText(s); t.setTextSize(easy && size<23?size+2:size); t.setTextColor(color); t.setIncludeFontPadding(false);
        t.setLineSpacing(dp(2),1);
        if(bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        p.addView(t,-2,-2); return t;
    }
    TextView heading(LinearLayout parent,String title,int size) {
        TextView text=label(parent,title,size,WHITE,true);
        if(Build.VERSION.SDK_INT>=28)text.setAccessibilityHeading(true);
        return text;
    }
    void leadingIcon(TextView label,int resource,ColorStateList tint) {
        Drawable icon=getDrawable(resource).mutate();
        icon.setBounds(0,0,dp(20),dp(20));
        label.setCompoundDrawablePadding(dp(7));
        label.setCompoundDrawablesRelative(icon,null,null,null);
        label.setCompoundDrawableTintList(tint);
    }
    void flex(View v) { v.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1)); }
    TextView action(String name,boolean primary,View.OnClickListener listener) {
        Button button=PlayerStyle.button(this,name,primary,false,easy?18:primary?16:15);
        button.setOnClickListener(listener);
        if(primary)button.setMinHeight(dp(easy?60:52));
        button.setOnFocusChangeListener((v,focused)->{
            if(focused) v.requestRectangleOnScreen(new Rect(0,-dp(8),v.getWidth(),v.getHeight()+dp(8)),true);
        });
        return button;
    }
    void pair(LinearLayout parent,TextView first,TextView second) {
        LinearLayout row=box(parent,!compact);
        row.setBaselineAligned(false);
        row.addView(first,-1,-2);
        row.addView(new Space(this),dp(8),dp(8));
        row.addView(second,-1,-2);
        if(!compact){flex(first);flex(second);}
    }
    LinearLayout card(LinearLayout p,String title,int icon) {
        space(p,tv?12:14);
        LinearLayout group=box(p,false);
        pad(group,16,tv?14:16);
        if(title==null){
            GradientDrawable hero=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0xff24344c,SURFACE,SURFACE});
            hero.setCornerRadius(dp(24));group.setBackground(hero);
        }else{
            group.setBackground(rounded(SURFACE,PlayerStyle.PANEL_RADIUS));
            leadingIcon(heading(group,title,18),icon,ColorStateList.valueOf(BLUE));space(group,10);
        }
        return group;
    }
    TextView metric(LinearLayout p,String desc) {
        LinearLayout col=box(p,compact);
        if(Build.VERSION.SDK_INT>=28)col.setScreenReaderFocusable(true);
        if(compact){
            TextView caption=label(col,desc,14,MUTED,false);flex(caption);
        }else{
            flex(col); col.setGravity(Gravity.CENTER_HORIZONTAL);
        }
        TextView number=label(col,"—",compact?19:27,WHITE,true);
        number.setFontFeatureSettings("tnum");
        if(!compact){space(col,3);label(col,desc,13,MUTED,false);}
        return number;
    }
    String date(long value) {
        return new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA).format(new Date(value));
    }
    void toast(String s) { Toast.makeText(this,s,Toast.LENGTH_LONG).show(); }
    private boolean testingAllowed(){return Terms.ready(this)&&Terms.testing(this);}
    private boolean requireTesting(){
        if(testingAllowed())return true;
        toast("请在直播设置中开启本机测速");
        return false;
    }
    private boolean serviceAvailable(){return Terms.ready(this)&&!AppConfig.service(this).isEmpty();}
    private boolean canIdentify(){return serviceAvailable()&&Terms.online(this);}
    private boolean subscriptions(){return Terms.ready(this)&&AppConfig.subscriptions(this);}

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs=Node.prefs(this); tv=Node.tv(this); easy=prefs.getBoolean("simple",false); reload();
        MonitorJob.migrate(this);
        ScrollView scroll=new ScrollView(this);
        scroll.setBackgroundColor(BG); scroll.setFillViewport(true);
        if(Build.VERSION.SDK_INT>=35)EdgeInsets.install(scroll);
        int width=getResources().getConfiguration().screenWidthDp;
        boolean columns=width>=720 || (tv && width>=660);
        int gutter=tv?36:columns?24:width<360?12:16;
        int panelWidth=(width-2*gutter-(columns?16:0))/(columns?2:1);
        // Account for card insets and text zoom before putting controls side by side.
        float scale=getResources().getConfiguration().fontScale;
        compact=panelWidth-32 < (easy?290:248)*scale;
        LinearLayout page=box(null,false);
        page.setGravity(Gravity.TOP); pad(page,gutter,tv?20:16);
        scroll.addView(page,-1,-2);
        boolean stackTitle=width-2*gutter<(easy?236:216)*scale;
        LinearLayout title=box(page,!stackTitle);
        title.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        title.setBaselineAligned(false);
        TextView pageTitle=heading(title,"线路质量",tv?28:26);
        TextView back=action("返回直播",false,v->onBackPressed());
        leadingIcon(back,R.drawable.ic_chevron_left,back.getTextColors());
        if(stackTitle)space(title,10);else flex(pageTitle);
        title.addView(back,-2,-2);

        LinearLayout left=page,right=page;
        if(columns) {
            LinearLayout cols=box(page,true); cols.setGravity(Gravity.TOP);
            cols.setBaselineAligned(false);
            left=box(cols,false); flex(left);
            cols.addView(new Space(this),dp(16),1);right=box(cols,false);flex(right);
        }
        LinearLayout panel=card(left,null,0);
        connection=label(panel,"",14,BLUE,false);
        space(panel,6); headline=label(panel,"",21,WHITE,true);
        // Untrusted playlist titles can be very long. Keep the stop control within reach.
        headline.setMaxLines(3);headline.setEllipsize(android.text.TextUtils.TruncateAt.END);
        space(panel,18);
        LinearLayout stats=box(panel,!compact);stats.setBaselineAligned(false);
        total=metric(stats,"全部线路");tried=metric(stats,"已检测");good=metric(stats,"可连接");
        space(panel,12);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(ColorStateList.valueOf(BLUE));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0xff40434f));
        progress.setContentDescription("检测进度");
        panel.addView(progress,-1,dp(10));
        space(panel,6); last=label(panel,"",13,MUTED,false);space(panel,16);
        full=action("检测全部",true,v->runBatch());
        panel.addView(full,-1,-2);space(panel,10);
        pair(panel,action("检测报告",false,v->report()),action("导出播放列表",false,v->{
            if(entries.isEmpty()){toast("当前列表没有可导出的频道");return;}
            new AlertDialog.Builder(this).setTitle("保存 M3U 播放列表")
              .setMessage("保留所有候选线路。已有检测记录时，优先排列近 7 天可达的地址。文件含原始链接，请妥善保管。")
              .setPositiveButton("选择位置",(d,w)->pick(5)).setNegativeButton("取消",null).show();
        }));
        // Keep the same control as the player. Updating checked state never grants permission.
        syncToggle=new Switch(this){
            @Override public boolean onTouchEvent(MotionEvent event){
                boolean handled=super.onTouchEvent(event);
                // A thumb drag commits directly in Switch, without calling performClick.
                if(event.getActionMasked()==MotionEvent.ACTION_UP && isChecked()!=ReportSync.enabled(MainActivity.this))
                    applySharing();
                return handled;
            }
        };
        syncToggle.setId(View.generateViewId());
        syncToggle.setText("自动共享线路质量");
        syncToggle.setTextSize(easy?19:16);
        syncToggle.setTypeface(Typeface.DEFAULT_BOLD);
        syncToggle.setFocusable(true);
        syncToggle.setSaveEnabled(false);
        PlayerStyle.switchStyle(syncToggle);
        syncToggle.setOnFocusChangeListener((v,focused)->{
            if(focused)v.requestRectangleOnScreen(new Rect(0,-dp(8),v.getWidth(),v.getHeight()+dp(40)),true);
        });
        syncStatus=new TextView(this);
        if(serviceAvailable()){
            space(left,12);
            LinearLayout cloud=box(left,false);
            cloud.setBackground(rounded(SURFACE,PlayerStyle.PANEL_RADIUS));
            pad(cloud,6,9);
            cloud.addView(syncToggle,-1,-2);
            syncStatus.setTextColor(MUTED);syncStatus.setTextSize(easy?16:14);
            syncStatus.setPadding(dp(10),dp(1),dp(10),dp(7));
            cloud.addView(syncStatus,-1,-2);
            syncToggle.setOnClickListener(v->applySharing());
        }else{
            syncToggle.setVisibility(View.GONE);
            syncStatus.setVisibility(View.GONE);
        }

        LinearLayout list=card(right,"检测范围",R.drawable.ic_list_filter);
        localInfo=label(list,"",14,WHITE,false);space(list,5);
        source=label(list,"",13,MUTED,false);space(list,12);
        pickProfile=action("",false,v->selectProfile());
        list.addView(pickProfile,-1,-2);space(list,8);
        TextView importList=action("导入本省 M3U",false,v->pick(3));
        if(subscriptions())pair(list,action("刷新订阅",false,v->fetchList(null)),importList);
        else list.addView(importList,-1,-2);

        LinearLayout controls=card(right,"当前网络",R.drawable.ic_signal);
        summary=label(controls,"",14,MUTED,false);space(controls,12);
        findRegion=action("识别省份",false,v->detectRegion());
        TextView manual=action("手动选择",false,v->locationDialog(Node.region(this),Node.carrier(this)));
        if(canIdentify())pair(controls,findRegion,manual);
        else {
            findRegion.setVisibility(View.GONE);
            controls.addView(manual,-1,-2);
        }
        auto=action("",false,v->toggleAuto());
        if(!tv)addOptional(controls,auto);
        space(right,12);
        label(right,"检测只判断线路能否连接，实际播放以画面为准。",13,MUTED,false);
        setContentView(scroll);
        refresh();
        if(tv){
            full.setFocusableInTouchMode(true);
            full.setNextFocusRightId(pickProfile.getId());
            pickProfile.setNextFocusLeftId(full.getId());
            full.post(()->full.requestFocus());
        }
    }
    // Keep Insets and WindowInsets.Type out of the activity's legacy class verifier.
    @android.annotation.TargetApi(35)
    private static final class EdgeInsets {
        static void install(View view) {
            view.setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets i=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                v.setPadding(i.left,i.top,i.right,i.bottom); return insets;
            });
        }
    }

    private void applySharing(){
        if(syncToggle.isChecked() && !requireTesting()){syncToggle.setChecked(false);return;}
        ReportSync.setEnabled(this,syncToggle.isChecked());
        refresh();
    }

    private void addOptional(LinearLayout parent,TextView action){
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.topMargin=dp(8);
        parent.addView(action,params);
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
        String scope=Node.offsetKey(this);
        if (!scope.equals(shownScope) || loadedAt!=prefs.getLong("updated",0)) {
            shownScope=scope;
            reload();
        }
        full.setKeepScreenOn(Node.busy && Node.manual);
        boolean testing=testingAllowed();
        android.net.Network network=Node.wifi(this);
        boolean ready=network!=null;
        boolean enabled=MonitorJob.scheduled(this);
        connection.setText(ready?Lists.location(this):tv?"请连接 Wi-Fi 或网线":"请连接 Wi-Fi");
        headline.setText(loading?"正在读取列表":Node.busy?Node.status:!testing?"本机测速未开启":
            !ready?"等待连接网络":entries.isEmpty()?"请添加播放列表":"线路检测");
        long end=scope.equals(prefs.getString("last.http.scope",""))?prefs.getLong("ended.http",0):0;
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
        last.setText(end>0?date(end)+"   "+prefs.getString("last.http",""):
            testing && prefs.getBoolean("quietChecks",true)?"播放稳定后自动检测":"仅显示本机检测结果");
        if(serviceAvailable()){
            boolean sync=ReportSync.enabled(this);
            syncToggle.setChecked(sync);
            long attempt=scope.equals(prefs.getString(ReportSync.LAST_SCOPE,""))?prefs.getLong(ReportSync.TIME,0):0;
            String message=!testing?"先在直播设置中开启本机测速":!sync?"开启后自动上传检测结果，帮助大家选线":
                Node.syncing?"正在同步…":!prefs.getBoolean("quietChecks",true)?"全测完成后自动同步":
                !Node.unmetered(this,network)?"连接非计费网络后自动同步":
                attempt>0?date(attempt)+"  "+prefs.getString(ReportSync.STATUS,""):
                "播放稳定后自动同步";
            syncStatus.setText(message);
        }
        full.setEnabled(!Node.syncing&&!loading);
        int remaining=Node.remaining(this,entries);
        full.setText(Node.syncing?"正在同步…":Node.busy?"停止检测":!testing?"本机测速未开启":!ready?"检查网络":
            remaining>0?"继续检测  ·  余 "+remaining+" 条":"检测全部  ·  "+entries.size()+" 条");
        summary.setText(canIdentify()?"按当前网络识别省份和运营商，也可手动选择。":"按实际宽带选择省份和运营商。");
        auto.setVisibility(tv?View.GONE:View.VISIBLE);
        auto.setText(enabled?"充电时每日全测 · 已开启":"充电时每日全测 · 已关闭");
        String profile="extra".equals(selection)?"扩展列表":"all".equals(selection)?"本省 + 全国":"cn".equals(selection)?"仅全国":"hn".equals(selection)?"仅河南":"仅本省";
        boolean builtIn=AppConfig.hasList(this,"cn")||AppConfig.hasList(this,"hn");
        if(!builtIn && !"extra".equals(selection))profile="本省导入列表";
        pickProfile.setText("切换范围 · "+profile);
        localInfo.setText("本省 "+localCount+" 条"+(builtIn?" · 全国 "+nationalCount+" 条":"")+" · 已选 "+entries.size()+" 条");
        String hint=localCount==0?(builtIn?"可导入本省 M3U，也可只测全国。":"手动选择省份后可导入本省 M3U。"):
            Lists.file(this,Lists.importedId(this)).getBaseFile().exists()?"本省含导入列表":Regional.description(this);
        if(regionalOnly>0)hint="另有 "+regionalOnly+" 条专网或 RTSP 线路，仅用于播放，不批量检测。";
        if(builtIn&&(prefs.getBoolean("stale.hn",false)||prefs.getBoolean("stale.cn",false)))hint+=" · 刷新失败，沿用缓存";
        source.setText("extra".equals(selection)?"已导入的独立列表保存在本机，不随订阅刷新。":hint);
    }

    void selected(String profile) {
        if(blocked())return;
        prefs.edit().putString("profile",profile).remove("last.http").remove("ended.http").remove(ReportSync.TIME).apply();
        reload();refresh();
    }
    void selectProfile() {
        if(blocked())return;
        boolean extra=Lists.file(this,"extra").getBaseFile().exists();
        boolean cn=AppConfig.hasList(this,"cn"),hn=AppConfig.hasList(this,"hn");
        Map<String,String> choices=new LinkedHashMap<>();
        if(cn){choices.put("all","本省 + 全国（合并去重）");choices.put("cn","仅全国");}
        choices.put("custom",cn||hn?"仅本省":"本省导入列表");
        if(hn)choices.put("hn","仅河南");
        if(extra)choices.put("extra","已导入列表");
        String[] values=choices.keySet().toArray(new String[0]);
        String[] labels=choices.values().toArray(new String[0]);
        int count=values.length;
        int index=Lists.index(values,selection);
        new AlertDialog.Builder(this).setTitle("选择检测范围")
          .setSingleChoiceItems(labels,index<count?index:0,(d,i)->{
              d.dismiss();
              if("custom".equals(values[i]) && localCount==0){toast("请先导入本省 M3U");return;}
              selected(values[i]);
          }).setNegativeButton("取消",null).show();
    }

    private void confirmArea(){
        if(canIdentify())detectRegion();
        else locationDialog(Node.region(this),Node.carrier(this));
    }

    void detectRegion() {
        if(!canIdentify()||blocked())return;
        android.net.Network selectedNetwork=Node.wifi(this);
        if(selectedNetwork==null){toast(tv?"请连接有线网络或 Wi-Fi":"请连接 Wi-Fi");return;}
        loading=true;findRegion.setText("识别中…");
        new Thread(()->{
            String[] detected;
            try {detected=canIdentify()?Lists.detect(this):new String[]{"00","unknown"};}catch(Exception e){detected=new String[]{"00","unknown"};}
            final String[] guess=detected;
            runOnUiThread(()->{
                loading=false;findRegion.setText("识别省份");
                if(isFinishing()||isDestroyed())return;
                if(!canIdentify())return;
                if(!selectedNetwork.equals(Node.wifi(this))){toast("网络已切换，请重新识别");return;}
                if("00".equals(guess[0])){toast("未能确定省份，请手动选择");locationDialog(Node.region(this),Node.carrier(this));}
                else locationDialog(guess[0],guess[1]);
            });
        },"KankanRegion").start();
    }

    void locationDialog(String code,String carrier) {
        locationDialog(code,carrier,null);
    }
    private void locationDialog(String code,String carrier,Uri pendingImport) {
        if(blocked())return;
        LinearLayout fields=box(null,false);pad(fields,20,12);
        label(fields,"请按实际宽带选择省份和运营商。确认后固定使用该地区。"+
            (canIdentify()?"可在直播设置中恢复按 IP 自动识别。":""),14,MUTED,false);
        Spinner province=new Spinner(this), isp=new Spinner(this);
        province.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,Lists.names));
        isp.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,Lists.carrierNames));
        province.setSelection(Lists.index(Lists.codes,code));isp.setSelection(Lists.index(Lists.carriers,carrier));
        province.setContentDescription("省份");isp.setContentDescription("运营商");
        province.setMinimumHeight(dp(56));isp.setMinimumHeight(dp(56));
        fields.addView(province,-1,-2);fields.addView(isp,-1,-2);
        ScrollView scroller=new ScrollView(this);scroller.addView(fields,-1,-2);
        new AlertDialog.Builder(this).setTitle("确认网络地区").setView(scroller)
          .setPositiveButton(subscriptions()?"使用本省 + 全国":"确认",(d,w)->{
              if(blocked())return;
              Regional.Area area=new Regional.Area(Lists.codes[province.getSelectedItemPosition()],
                  Lists.carriers[isp.getSelectedItemPosition()]);
              if(pendingImport!=null&&"00".equals(area.code)){toast("导入前请选择省份");return;}
              android.net.Network n=Node.wifi(this);
              if(!Regional.select(this,area,false,n,true))return;
              reload();refresh();
              if(pendingImport!=null){fetchList(pendingImport);return;}
              if(n==null||!subscriptions()||!AppConfig.directory(this))return;
              loading=true;
              LiveActivity.AREA_IO.execute(()->{
                  String result="";
                  if(subscriptions()&&AppConfig.directory(this)){
                      Regional.updateDirectory(this,n,false);
                      result=Regional.refresh(this,n,false,id->Regional.download(this,n,id),
                          ()->subscriptions()&&AppConfig.directory(this)&&!isDestroyed()&&!isFinishing()&&
                              n.equals(Node.wifi(this))&&Regional.area(this).key().equals(area.key()));
                  }
                  final String note=result;
                  runOnUiThread(()->{
                      loading=false;
                      if(isDestroyed()||isFinishing())return;
                      reload();refresh();if(!note.isEmpty())toast(note);
                  });
              });
          }).setNegativeButton("取消",null).show();
    }

    void runBatch() {
        if(Node.busy){Node.cancel();return;}
        if(!requireTesting()||blocked())return;
        if(Node.wifi(this)==null){toast(tv?"请连接网线或 Wi-Fi":"请连接 Wi-Fi");return;}
        if(entries.isEmpty() && !prefs.getBoolean("located",false) && "all".equals(selection)){
            confirmArea();return;
        }
        if(entries.isEmpty()){toast(subscriptions()?"当前列表为空，请选择全国或导入本省 M3U":"请先导入 M3U 列表");return;}
        int size=Node.plan(this,entries).size();
        new AlertDialog.Builder(this).setTitle("检查 "+size+" 条地址？")
            .setMessage("检测期间请保持此页面打开。停止后可继续。")
            .setPositiveButton("开始",(d,w)->{
                if(!requireTesting())return;
                if(!Node.start(this,true,()->{}))toast("请确认当前网络可用");
                refresh();
            }).setNegativeButton("取消",null).show();
    }
    void toggleAuto() {
        if(MonitorJob.scheduled(this)){MonitorJob.schedule(this,false);if(Node.busy && !Node.manual)Node.cancel();refresh();return;}
        if(!requireTesting()||blocked())return;
        if(!Node.unmetered(this,Node.wifi(this))){toast("请连接非计费 Wi-Fi");return;}
        if(entries.isEmpty()&&!prefs.getBoolean("located",false)&&"all".equals(selection)){confirmArea();return;}
        new AlertDialog.Builder(this).setTitle("充电时每日全测？")
            .setMessage("每天在充电且连接非计费 Wi-Fi 时检测一次。随时可以关闭。")
            .setPositiveButton("开启",(d,w)->{
                if(!requireTesting())return;
                if(!MonitorJob.schedule(this,true))toast("系统未接受任务");
                refresh();
            })
            .setNegativeButton("取消",null).show();
    }
    void pick(int request) {
        boolean export=request!=3;
        Intent i=new Intent(export?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE); i.setType(request==5?"audio/x-mpegurl":export?"application/json":"*/*");
        if(export)i.putExtra(Intent.EXTRA_TITLE,request==5?"kankan.m3u":"kankan-report.json");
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
        if(uri==null&&!subscriptions())return;
        if(uri==null&&"extra".equals(selection)){toast("当前是本地列表，请先切换到在线订阅");return;}
        if(uri==null&&Node.viewNetwork(this)==null){toast("请先连接网络");return;}
        if(MonitorJob.scheduled(this)) {toast("更换播放列表前请先关闭自动检测");return;}
        if(uri!=null&&"00".equals(Node.region(this))) {locationDialog("00","unknown",uri);return;}
        loading=true;refresh();
        String id=Lists.localId(this);
        boolean hn=("41".equals(Node.region(this))&&"mobile".equals(Node.carrier(this)))||"hn".equals(selection);
        new Thread(()->{
            Map<String,byte[]> updates=new LinkedHashMap<>();
            StringBuilder detail=new StringBuilder();
            for(String key:uri!=null?new String[]{id}:hn?new String[]{"cn","hn"}:new String[]{"cn"}) {
                if(uri==null&&!AppConfig.hasList(this,key))continue;
                String name=key.equals("hn")?"河南":key.equals("cn")?"全国":"本省";
                try {
                    byte[] bytes=uri==null?Lists.download(this,key):Node.read(getContentResolver().openInputStream(uri));
                    detail.append(name+" "+Node.parse(bytes).size()+" 条\n");
                    updates.put(key,bytes);
                }catch(Exception e){detail.append(name+" 读取失败，保留原列表\n");}
            }
            byte[] rules=null;
            if(uri==null&&!updates.isEmpty()&&OfficialBlocklist.enabled(this)){
                try{rules=Lists.get(this,AppConfig.asset(this,"blocklist.json"));}catch(IOException|RuntimeException ignored){}
            }
            byte[] downloadedRules=rules;
            runOnUiThread(()->{
                loading=false;refresh();
                if(isFinishing()||isDestroyed())return;
                if(updates.isEmpty()){toast(detail.toString());return;}
                new AlertDialog.Builder(this).setTitle("更新播放列表？")
                    .setMessage(detail.toString()+(uri==null?"已使用在线订阅。手机开启定时检测后每天尝试更新。":"导入文件将用于当前省份和运营商。"))
                    .setPositiveButton("更新",(d,w)->{
                        try{
                            for(Map.Entry<String,byte[]> change:updates.entrySet())
                                Lists.save(this,change.getKey(),change.getValue(),false);
                        }catch(IOException e){toast("部分文件未能保存");}
                        if(downloadedRules!=null&&Terms.ready(this)){
                            try{OfficialBlocklist.install(this,downloadedRules);}catch(IOException|RuntimeException ignored){}
                        }
                        reload();refresh();
                    }).setNegativeButton("取消",null).show();
            });
        },"KankanLists").start();
    }
    void report() {
        JSONArray data=Node.report(this,entries);
        if(data.length()==0){toast("完成第一条检测后即可查看报告");return;}
        List<JSONObject> rows=new ArrayList<>();
        for(int i=0;i<data.length();i++)rows.add(data.optJSONObject(i));
        Collections.sort(rows,(x,y)->Long.compare(y.optLong("time"),x.optLong("time")));
        ArrayAdapter<JSONObject> reportRows=new ArrayAdapter<JSONObject>(this,0,rows) {
            @Override public View getView(int position,View recycled,ViewGroup parent){
                LinearLayout item=(LinearLayout)recycled;
                if(item==null){
                    item=box(null,false);
                    pad(item,20,12);item.setMinimumHeight(dp(56));
                    label(item,"",16,WHITE,true);
                    label(item,"",13,MUTED,false);
                }
                JSONObject row=getItem(position);
                TextView result=(TextView)item.getChildAt(0);
                TextView details=(TextView)item.getChildAt(1);
                result.setText(row.optString("channel")+" · "+row.optString("reason"));
                details.setText(row.optInt("responseMs")+" ms · 通过 "+row.optInt("passes")+"/"+
                    row.optInt("samples")+" · "+date(row.optLong("time")));
                return item;
            }
        };
        new AlertDialog.Builder(this).setTitle("链接状态 · 响应耗时")
           .setAdapter(reportRows,null)
           .setPositiveButton("导出 JSON",(d,w)->pick(4)).setNegativeButton("关闭",null).show();
    }
}
