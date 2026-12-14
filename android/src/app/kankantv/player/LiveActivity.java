package app.kankantv.player;

import android.app.Activity;
import android.app.Dialog;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.io.IOException;
import org.json.JSONObject;
import app.kankantv.player.ChannelGuide.Channel;

/** Viewing is explicit and local. No player is allocated for a scan or on launch. */
public class LiveActivity extends Activity {
    static final int BG=0xff091619, PANEL=0xff12272b, TEXT=0xffeff8f6, MUTED=0xffa1bbb9;
    static final int MINT=0xff8ceec8, HIGHLIGHT=0xffffd27d, INK=0xff0a2c26;
    static final int MATCH=-1, WRAP=-2;
    final Handler main = new Handler(Looper.getMainLooper());
    String number="";
    TextView numberBadge;
    final Runnable tuneNumber=()->confirmNumber();
    final Runnable hide = () -> setOverlay(false);
    List<Channel> all=Collections.emptyList(), shown=Collections.emptyList();
    Channel channel;
    LiveSession session;
    int generation, line, attempts, videoWidth, videoHeight;
    String group="", query="";
    boolean logos, fetching;
    GuideNow guide;
    final Runnable updateClock=new Runnable(){
        @Override public void run() {
            if(foreground){render();main.postDelayed(this,60000);}
        }
    };
    boolean favOnly, tv, wide, fullscreen, paused, rendering, failed, foreground;
    String message="正在打开直播";
    private QuietChecks quiet;
    private TvPairing pairing;
    private Dialog chooser;
    boolean simple, longConfirm;
    private boolean automatic;
    private int fallback;
    final Runnable reconnect=()->{
        if(foreground && failed && channel!=null){
            if(networkAvailable()){attempts=0;channel=ChannelGuide.ranked(this,channel);playLine(0);}
            else waitForNetwork();
        }
    };
    void waitForNetwork(){main.removeCallbacks(reconnect);main.postDelayed(reconnect,3000);}

    FrameLayout root, stage;
    SurfaceView surface;
    LinearLayout top, body, playerPane, directory, overlay, controls;
    TextView name, info, toggle, source, star, expand, scope, filter, saved, find, empty, caption;
    ListView list;
    GuideAdapter adapter;
    Cover cover;

    int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    void pad(View v,int x,int y){v.setPadding(dp(x),dp(y),dp(x),dp(y));}
    LinearLayout stack(boolean row){
        LinearLayout v=new LinearLayout(this);
        v.setOrientation(row?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER_VERTICAL); return v;
    }
    void gap(LinearLayout p,int n){
        boolean row=p.getOrientation()==LinearLayout.HORIZONTAL;
        p.addView(new Space(this),row?dp(n):1,row?1:dp(n));
    }
    void grow(LinearLayout p,View v,float weight){
        boolean row=p.getOrientation()==LinearLayout.HORIZONTAL;
        p.addView(v,new LinearLayout.LayoutParams(row?0:MATCH,row?WRAP:0,weight));
    }
    TextView text(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);t.setGravity(Gravity.CENTER_VERTICAL);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    GradientDrawable bg(int color,int radius){
        GradientDrawable d=new GradientDrawable();
        d.setColor(color);d.setCornerRadius(dp(radius));return d;
    }
    void style(TextView t,boolean accent){
        StateListDrawable d=new StateListDrawable();
        int[][] states={{android.R.attr.state_focused},{android.R.attr.state_pressed},{}};
        d.addState(states[0],bg(HIGHLIGHT,12));d.addState(states[1],bg(0xffa6d9cb,12));
        d.addState(states[2],bg(accent?MINT:PANEL,12));
        t.setBackground(d);
        t.setTextColor(new ColorStateList(states,new int[]{INK,INK,accent?INK:TEXT}));
        pad(t,tv?13:9,7);
    }
    TextView button(String s,View.OnClickListener click){
        TextView t=text(s,tv?15:14,TEXT,true);t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(tv?40:44));t.setId(View.generateViewId());
        t.setFocusable(true);t.setOnClickListener(click);style(t,false);return t;
    }
    private final Set<Dialog> openSheets=new HashSet<>();
    private AlertDialog.Builder menuBuilder(){
        return new AlertDialog.Builder(this) {
            @Override public AlertDialog create(){
                AlertDialog dialog=super.create();
                openSheets.add(dialog);
                dialog.setOnDismissListener(d->openSheets.remove(dialog));
                return dialog;
            }
        };
    }

    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        tv=Node.tv(this);
        quiet=new QuietChecks(this);
        simple=Node.prefs(this).getBoolean("simple",false);
        logos=Node.prefs(this).getBoolean("stationLogos",false);
        root=new FrameLayout(this);root.setBackgroundColor(BG);
        if(Build.VERSION.SDK_INT>=35)root.setOnApplyWindowInsetsListener((v,i)->{
            Insets in=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(in.left,in.top,in.right,in.bottom);return i;
        });
        LinearLayout page=stack(false);
        root.addView(page,MATCH,MATCH);
        top=stack(true);pad(top,tv?27:12,tv?10:7);
        ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.icon);
        top.addView(logo,dp(34),dp(34));gap(top,8);
        grow(top,text("看看直播",tv?21:18,TEXT,true),1);
        scope=button("列表",v->scopeDialog());top.addView(scope);gap(top,7);
        TextView check=button("链接检测",v->openDetector());
        top.addView(check);gap(top,7);
        TextView more=button("更多",v->extras());more.setContentDescription("更多来源、播放器和开源许可");
        top.addView(more,WRAP,WRAP);
        page.addView(top,MATCH,WRAP);
        body=stack(false);grow(page,body,1);
        playerPane=stack(false);playerPane.setGravity(Gravity.TOP);
        stage=new FrameLayout(this);stage.setBackgroundColor(Color.BLACK);
        surface=new SurfaceView(this);
        stage.addView(surface,new FrameLayout.LayoutParams(MATCH,MATCH,Gravity.CENTER));
        cover=new Cover(this);
        stage.addView(cover,MATCH,MATCH);
        numberBadge=text("",26,INK,true);pad(numberBadge,14,6);numberBadge.setBackground(bg(HIGHLIGHT,10));
        numberBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams corner=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.TOP|Gravity.END);
        corner.setMargins(dp(12),dp(12),dp(12),dp(12));stage.addView(numberBadge,corner);
        stage.setOnClickListener(v->{
            if(fullscreen) {
                if(overlay.getVisibility()==View.VISIBLE && failed){setOverlay(false);}
                else showChannels();
            }
            else if(channel!=null && session!=null) setFull(true);
            else if(channel!=null)togglePlay();
            else if(!shown.isEmpty()) choose(shown.get(0));
        });
        GestureDetector swipes=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){return true;}
            public boolean onSingleTapConfirmed(MotionEvent e){return stage.performClick();}
            public boolean onDoubleTap(MotionEvent e){quickMenu();return true;}
            public void onLongPress(MotionEvent e){quickMenu();}
            public boolean onFling(MotionEvent a,MotionEvent b,float vx,float vy){
                if(a==null||b==null)return false;
                float x=b.getX()-a.getX(),y=b.getY()-a.getY();
                if(Math.max(Math.abs(x),Math.abs(y))<dp(46))return false;
                if(Math.abs(x)>Math.abs(y))changeLine(x<0?1:-1); else step(y<0?1:-1);
                return true;
            }
        });
        stage.setOnTouchListener((v,e)->swipes.onTouchEvent(e));
        stage.setClickable(true);stage.setFocusable(false);
        stage.setContentDescription("点击播放或进入全屏");
        stage.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(r-l!=or-ol||b-t!=ob-ot)fit();
        });
        overlay=stack(false);pad(overlay,12,10);overlay.setBackgroundColor(0xe60b191c);
        LinearLayout title=stack(true);name=text("",17,TEXT,true);grow(title,name,1);
        star=button("☆ 收藏",v->favorite());title.addView(star);
        info=text("",12,MUTED,false);
        LinearLayout names=stack(false);names.addView(title,MATCH,WRAP);
        names.addView(info,MATCH,WRAP);
        overlay.addView(names,MATCH,WRAP);gap(overlay,8);
        controls=stack(true);
        toggle=button("播放",v->togglePlay());style(toggle,true);
        source=button("线路",v->lines());expand=button("全屏",v->setFull(!fullscreen));
        List<TextView> buttons=Arrays.asList(button("上一台",v->step(-1)),toggle,
                button("下一台",v->step(1)),source,expand);
        for(TextView b:buttons){
            b.setPadding(dp(2),0,dp(2),0);
            if(controls.getChildCount()>0)gap(controls,5);
            grow(controls,b,1);
        }
        overlay.addView(controls,MATCH,WRAP);
        playerPane.addView(stage);playerPane.addView(overlay,MATCH,WRAP);
        directory=stack(false);pad(directory,tv?12:10,8);
        LinearLayout filters=stack(true);
        filter=button("全部",v->groupDialog());saved=button("收藏",v->{favOnly=!favOnly;applyFilter(true);});
        find=button("搜索",v->search());
        grow(filters,filter,1.3f);gap(filters,6);grow(filters,saved,1);gap(filters,6);grow(filters,find,1);
        directory.addView(filters,MATCH,WRAP);gap(directory,8);
        caption=text("",12,MUTED,false);pad(caption,6,2);directory.addView(caption,MATCH,WRAP);
        empty=text("",14,MUTED,false);empty.setSingleLine(false);pad(empty,14,20);
        directory.addView(empty,MATCH,WRAP);
        list=new ListView(this);list.setDivider(null);list.setDividerHeight(dp(4));
        list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setItemsCanFocus(false);list.setId(View.generateViewId());
        adapter=new GuideAdapter();list.setAdapter(adapter);
        list.setOnItemClickListener((p,v,pos,id)->choose(shown.get(pos)));
        list.setOnItemLongClickListener((p,v,pos,id)->{
            ChannelGuide.toggleFavorite(this,shown.get(pos).id);applyFilter(false);return true;
        });
        list.setOnFocusChangeListener((v,has)->adapter.notifyDataSetChanged());
        grow(directory,list,1);
        layoutPage();
        setContentView(root);
        if(state!=null){
            group=state.getString("group","");query=state.getString("query","");
            favOnly=state.getBoolean("favorites");
        }
        reload();
        if(GuideNow.cached(this))readGuide(false);

    }

    void layoutPage(){
        Configuration config=getResources().getConfiguration();
        wide=tv || config.orientation==Configuration.ORIENTATION_LANDSCAPE || config.screenWidthDp>=740;
        body.removeAllViews();
        body.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        if(wide){
            pad(body,tv?22:6,6);
            body.addView(playerPane,new LinearLayout.LayoutParams(0,MATCH,1.75f));
            body.addView(directory,new LinearLayout.LayoutParams(0,MATCH,1));
            stage.setLayoutParams(new LinearLayout.LayoutParams(MATCH,0,1));
        }else{
            pad(body,0,0);
            body.addView(playerPane,MATCH,WRAP);grow(body,directory,1);
            int width=getResources().getDisplayMetrics().widthPixels;
            stage.setLayoutParams(new LinearLayout.LayoutParams(MATCH,
                Math.min(width*9/16,getResources().getDisplayMetrics().heightPixels/3)));
        }
        if(fullscreen)pad(body,0,0);
        fit();
    }

    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        layoutPage();if(fullscreen)fillStage();
    }
    @Override protected void onSaveInstanceState(Bundle b){
        b.putString("group",group);b.putString("query",query);b.putBoolean("favorites",favOnly);
        super.onSaveInstanceState(b);
    }
    @Override protected void onStart(){
        super.onStart();
        if(foreground)return;
        foreground=true;
        main.postDelayed(updateClock,60000);
        if(autoOpen())openLast();
    }
    boolean autoOpen(){return true;}

    void openLast(){
        if(!foreground)return;
        query=group="";
        favOnly=simple && !ChannelGuide.filter(this,all,"","",true).isEmpty();
        applyFilter(false);
        if(shown.isEmpty()){
            setFull(false);message="没有可用频道，请选择全国或导入列表";render();return;
        }
        Channel first=shown.get(0);
        String last=Node.prefs(this).getString("lastStation","");
        for(Channel ch:shown)if(ch.id.equals(last)){first=ch;break;}
        setFull(true);
        startChannel(first,true);
    }

    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        setIntent(intent);
        if(!foreground)return;
        if(session==null||failed||paused)openLast();
        else {setFull(true);setOverlay(false);}
    }

    @Override protected void onResume(){
        super.onResume();
        if(fullscreen)systemBars(true);
    }
    @Override protected void onStop(){
        foreground=false;clearNumber();
        if(pairing!=null)pairing.close();
        for(Dialog popup:new ArrayList<>(openSheets))popup.dismiss();
        openSheets.clear();
        if(chooser!=null&&chooser.isShowing())chooser.dismiss();
        main.removeCallbacks(updateClock);release();super.onStop();
    }
    @Override protected void onRestart(){
        super.onRestart();reload();
    }
    @Override protected void onDestroy(){release();super.onDestroy();}

    void reload(){
        all=ChannelGuide.load(this);
        if(channel!=null){
            String id=channel.id;channel=null;
            for(Channel e:all)if(e.id.equals(id)){channel=e;break;}
            line=0;
        }
        if(!group.isEmpty() && ChannelGuide.filter(this,all,group,"",false).isEmpty())group="";
        String value=Node.profile(this);
        scope.setText(value.equals("extra")?"扩展":value.equals("all")?"本省+全国":value.equals("cn")?"全国":value.equals("hn")?"河南":"本省");
        message=channel==null?(Node.region(this).equals("00")&&value.equals("all")?"尚未选省份，显示全国频道":"点频道或按播放开始观看"):"按播放继续";
        failed=false;applyFilter(false);
    }

    void applyFilter(boolean reset){
        clearNumber();
        shown=ChannelGuide.filter(this,all,group,query,favOnly);
        filter.setText(group.isEmpty()?"全部分组 ▾":group+" ▾");saved.setText(favOnly?"★ 已收藏":"☆ 收藏");
        style(saved,favOnly);find.setText(query.isEmpty()?"搜索":"清除搜索");
        caption.setText(shown.size()+" 个频道  ·  "+(query.isEmpty()?"长按频道收藏":query));
        empty.setVisibility(shown.isEmpty()?View.VISIBLE:View.GONE);
        empty.setText(all.isEmpty()?"暂无频道，点顶部列表切换到全国或导入 M3U。":"当前筛选没有频道，请切换分组或取消筛选。");
        list.setVisibility(shown.isEmpty()?View.GONE:View.VISIBLE);
        render();
        if(reset&&!shown.isEmpty())list.setSelection(0);
    }

    void scopeDialog(){
        String[] values={"all","cn","hn","custom","extra"};
        menuBuilder().setTitle("频道与检测共用列表")
            .setItems(new String[]{"本省 + 全国","仅全国","仅河南","仅本省","扩展列表 · myTV","管理列表、地区与导入"},(d,i)->{
                if(i==5){openDetector();return;}
                if(i==4&&Lists.one(this,"extra").isEmpty()){extras();return;}
                if(Node.busy){toast("当前正在检测，请稍后切换");return;}
                if(i==3&&Lists.local(this).isEmpty()){toast("暂无本省列表，可在链接检测页识别地区或导入");return;}
                release();
                Node.prefs(this).edit().putString("profile",values[i]).remove("ended.http")
                    .remove("last.http").remove(ReportSync.TIME).apply();
                query=group="";favOnly=false;channel=null;reload();openLast();
            }).show();
    }
    void groupDialog(){
        LinkedHashSet<String> groups=new LinkedHashSet<>();
        for(Channel c:all)groups.add(c.group);
        List<String> labels=new ArrayList<>(groups);labels.add(0,"全部分组");
        menuBuilder().setTitle("频道分组")
            .setItems(labels.toArray(new String[0]),(d,i)->{group=i==0?"":labels.get(i);applyFilter(true);}).show();
    }
    void search(){
        if(!query.isEmpty()){query="";applyFilter(true);return;}
        EditText input=new EditText(this);
        input.setHint("频道名或分组");input.setSingleLine();input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        AlertDialog dialog=menuBuilder().setTitle("搜索频道").setView(input)
            .setPositiveButton("搜索",(d,i)->{query=input.getText().toString().trim();applyFilter(true);})
            .setNegativeButton("取消",null).create();
        input.setOnEditorActionListener((v,action,e)->{
            if(action!=EditorInfo.IME_ACTION_SEARCH)return false;
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();return true;
        });
        dialog.show();
    }
    void favorite(){
        if(channel==null)return;
        ChannelGuide.toggleFavorite(this,channel.id);applyFilter(false);
    }
    void extras(){
        String[] items={"导入 myTV 综合订阅","导入地方卫视","网页频道 · 浏览器打开",
            "更新节目单 · myEPG",logos?"关闭在线台标":"开启在线台标 · myTVlogo",
            "导出给 VsTV · M3U","交给 myTV 播放或添加订阅","关于与开源许可","自动选源与回传","手机扫码管理","长辈模式与快捷操作"};
        menuBuilder().setTitle("来源与播放器").setItems(items,(d,i)->{
            switch(i){
                case 0: confirmImport(PublicFeeds.PLAYLIST,false);break;
                case 1: confirmImport(PublicFeeds.LOCAL,false);break;
                case 2: confirmImport(PublicFeeds.WEB,true);break;
                case 3: readGuide(true);break;
                case 4: logos=!logos;Node.prefs(this).edit().putBoolean("stationLogos",logos).apply();
                    adapter.notifyDataSetChanged();toast(logos?"已开启在线台标":"已关闭在线台标");break;
                case 5: exportList();break;
                case 6: externalPlayer();break;
                case 8:automation();break;
                case 9:pairPhone();break;
                case 10:quickMenu();break;
                default: about();
            }
        }).show();
    }
    void confirmImport(String[] urls,boolean web){
        if(fetching||Node.busy){toast("请等待当前任务完成");return;}
        if(!web && MonitorJob.scheduled(this)){
            toast("导入前请到链接检测页关闭自动检测");return;
        }
        menuBuilder().setTitle(web?"读取网页频道？":"选择外部订阅分组")
            .setMessage("从 mytv-android 的公开仓库读取清单，请确认有权使用。"+
                (web?"网页在外部浏览器打开，不执行订阅脚本。":"只保留支持的 HTTP(S) 直链，不导入脚本或占位符。将独立保存为扩展列表。"))
            .setPositiveButton("读取",(d,w)->readFeed(urls,web)).setNegativeButton("取消",null).show();
    }
    void readFeed(String[] urls,boolean web){
        fetching=true;toast("正在读取清单…");
        new Thread(()->{
            try{
                List<Catalog.Entry> rows=PublicFeeds.fetch(this,urls,web);
                runOnUiThread(()->{
                    fetching=false;
                    if(!foreground)return;
                    if(web)webChannels(rows);else importGroups(rows);
                });
            }catch(Exception e){runOnUiThread(()->{fetching=false;toast("未取得有效清单，当前列表未改变");});}
        },"KankanFeed").start();
    }
    void importGroups(List<Catalog.Entry> rows){
        Map<String,Integer> groups=new LinkedHashMap<>();
        for(Catalog.Entry e:rows)groups.put(e.group,groups.getOrDefault(e.group,0)+1);
        List<String> keys=new ArrayList<>(groups.keySet());
        String[] labels=new String[keys.size()];
        boolean[] checked=new boolean[keys.size()];
        for(int i=0;i<keys.size();i++){
            String g=keys.get(i);labels[i]=(g.isEmpty()?"未分组":g)+"   ·   "+groups.get(g);
            checked[i]=rows.size()<=2000;
        }
        AlertDialog dialog=menuBuilder().setTitle("选择分组 · 最多 2,000 条")
            .setMultiChoiceItems(labels,checked,(d,i,v)->checked[i]=v)
            .setPositiveButton("替换扩展列表",null).setNegativeButton("取消",null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            Set<String> selected=new HashSet<>();int count=0;
            for(int i=0;i<keys.size();i++)if(checked[i]){selected.add(keys.get(i));count+=groups.get(keys.get(i));}
            if(count==0||count>2000){toast("当前选中 "+count+" 条，请选 1 至 2,000 条");return;}
            try{
                Lists.saveExtra(this,PublicFeeds.subset(rows,selected));
                dialog.dismiss();release();channel=null;group=query="";favOnly=false;reload();openLast();
                toast("已导入 "+count+" 条线路");
            }catch(IOException e){toast("未能保存，请减少分组或等待任务完成");}
        });
    }
    void webChannels(List<Catalog.Entry> rows){
        String[] names=new String[rows.size()];
        for(int i=0;i<names.length;i++){
            Catalog.Entry e=rows.get(i);
            names[i]=e.name+"  ·  "+android.net.Uri.parse(e.url).getHost();
        }
        menuBuilder().setTitle("网页频道 · 打开外部网页")
            .setItems(names,(d,i)->{
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(rows.get(i).url))
                        .addCategory(Intent.CATEGORY_BROWSABLE));
                }catch(RuntimeException e){toast("本设备没有可用浏览器");}
            }).show();
    }
    void readGuide(boolean online){
        if(online&&fetching){toast("请等待当前任务完成");return;}
        if(online){fetching=true;toast("正在更新节目单…");}
        Context app=getApplicationContext();
        new Thread(()->{
            try {
                GuideNow result=online?GuideNow.refresh(app):GuideNow.load(app);
                runOnUiThread(()->{
                    if(online)fetching=false;
                    if(isDestroyed()||isFinishing()||(!online&&guide!=null))return;
                    guide=result;render();
                    if(online)toast("节目单已更新");
                });
            }catch(Exception e){
                if(online)runOnUiThread(()->{fetching=false;toast("节目单更新失败，保留原有数据");});
            }
        },"KankanGuide").start();
    }
    void exportList(){
        menuBuilder().setTitle("在 VsTV 中使用")
            .setMessage("将当前列表和优选线路保存为 M3U 文件。在 VsTV 的添加直播源中选择本地文件。导出的文件含真实地址，请仅供自用。")
            .setPositiveButton("保存 M3U",(d,w)->{
                try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("audio/x-mpegurl")
                    .putExtra(Intent.EXTRA_TITLE,"kankan-live.m3u"),14);}
                catch(RuntimeException ex){toast("设备无可用文件管理器");}
            }).setNegativeButton("取消",null).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=14||result!=RESULT_OK||data==null||data.getData()==null)return;
        new Thread(()->{
            try {
                byte[] bytes=Node.ranked(this).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                try(java.io.OutputStream out=getContentResolver().openOutputStream(data.getData(),"wt")){
                    out.write(bytes);
                }
                runOnUiThread(()->toast("已保存，可在 VsTV 导入"));
            }catch(Exception e){runOnUiThread(()->toast("未能保存列表"));}
        },"KankanExport").start();
    }
    static Intent myTvIntent(boolean subscribe,String url,String title) {
        android.net.Uri uri=new android.net.Uri.Builder().scheme("mytv").authority(subscribe?"add":"play")
            .appendQueryParameter("url",url).appendQueryParameter(subscribe?"name":"title",title).build();
        return new Intent(Intent.ACTION_VIEW,uri).setPackage("com.github.mytv.android");
    }
    void externalPlayer(){
        menuBuilder().setTitle("发送到已安装的 myTV 原版")
            .setItems(new String[]{"发送当前频道及线路地址","添加全国订阅","添加河南订阅"},(d,i)->{
                if(i==0&&channel==null){toast("请先选择频道");return;}
                String url=i==0?channel.sources.get(line).url:"https://kan.example.org/"+(i==1?"cn":"hn")+".m3u";
                String title=i==0?channel.name:i==1?"看看 · 全国":"看看 · 河南";
                try{startActivity(myTvIntent(i!=0,url,title));}
                catch(RuntimeException e){toast("未找到支持该功能的 myTV 原版，可直接使用内置播放器");}
            }).show();
    }

    void changeLine(int delta){
        if(channel==null)return;
        if(channel.sources.size()<=1){toast("当前频道只有一条线路");return;}
        attempts=0;playLine(Math.floorMod(line+delta,channel.sources.size()));
    }
    void about(){
        menuBuilder().setTitle("看看直播 · 1.5")
            .setMessage("播放采用 AndroidX Media3 ExoPlayer，移植了 VsTV 2.2.3 的直播缓冲、解码回退与数字选台逻辑（MIT）。请仅观看有权访问的内容，播放请求直接发往内容提供者。不会将观看记录或视频上传至检测服务。\n\n全屏控制栏隐藏后，遥控器数字键选台，上下换台、左右换线、确认选台，菜单键打开设置。手机上下滑动换台，左右滑动换线。")
            .setPositiveButton("知道了",null).setNeutralButton("开源许可",(d,w)->licenses()).show();
    }
    void licenses(){
        try {
            String licenses=new String(Node.read(getAssets().open("LICENSE-VSTV.txt")),java.nio.charset.StandardCharsets.UTF_8)+"\n"+new String(Node.read(getAssets().open("NOTICE.txt")),java.nio.charset.StandardCharsets.UTF_8)+"\n"+new String(Node.read(getAssets().open("LICENSE-2.0.txt")),java.nio.charset.StandardCharsets.UTF_8);
            menuBuilder().setTitle("第三方组件").setMessage(licenses).setPositiveButton("关闭",null).show();
        } catch(Exception e) {toast("无法读取许可清单");}
    }
    void openDetector(){
        release();startActivity(new Intent(this,MainActivity.class));
    }

    void clearNumber(){
        main.removeCallbacks(tuneNumber);number="";
        if(numberBadge!=null)numberBadge.setVisibility(View.GONE);
    }
    void confirmNumber(){
        if(number.isEmpty())return;
        int position=Integer.parseInt(number)-1; clearNumber();
        if(position<0||position>=shown.size()){toast("当前列表没有该频道号");return;}
        choose(shown.get(position));list.setSelection(position);
    }
    void choose(Channel item){
        startChannel(item,false);
    }
    void startChannel(Channel item,boolean auto){
        clearNumber();
        automatic=auto;fallback=0;
        channel=ChannelGuide.ranked(this,item);attempts=0;
        playLine(0);
    }
    void step(int delta){
        if(shown.isEmpty()){toast("当前筛选没有频道");return;}
        int at=shown.indexOf(channel);
        int pos=at<0?(delta<0?shown.size()-1:0):Math.floorMod(at+delta,shown.size());
        choose(shown.get(pos));list.setSelection(pos);
    }
    void togglePlay(){
        if(channel==null){step(1);return;}
        if(session==null){attempts=0;playLine(line);return;}
        paused=!paused;
        if(paused){quiet.stop();message="已暂停";session.pause();}
        else{rendering=false;message="正在缓冲";session.resume();}
        render();
    }
    void lines(){
        if(channel==null){toast("请先选择频道");return;}
        String[] labels=new String[channel.sources.size()];
        for(int i=0;i<labels.length;i++){
            Catalog.Entry e=channel.sources.get(i);
            String measurement="未检测";
            try{
                JSONObject row=new JSONObject(Node.prefs(this).getString(Node.resultKey(this,e.id),"{}"));
                if(row.has("status"))measurement=(row.optInt("status")==0?"上次未连接":"HTTP "+row.optInt("status"))+" · "+row.optInt("responseMs")+" ms";
            }catch(Exception ignored){}
            labels[i]="线路 "+(i+1)+"    "+measurement;
        }
        menuBuilder().setTitle(channel.name+" · 选择线路")
            .setSingleChoiceItems(labels,line,(d,i)->{d.dismiss();attempts=0;playLine(i);}).show();
    }

    LiveSession createEngine(LiveEngine.Listener events){return new LiveEngine(this,surface,events);}
    boolean networkAvailable(){return Node.wifi(this)!=null;}

    void playLine(int index){
        release(); line=index;
        if(!foreground||channel==null)return;
        if(!networkAvailable()){fail(tv?"等待 Wi-Fi 或网线连接":"等待 Wi-Fi 连接");waitForNetwork();return;}
        Node.takePlayback();
        final int run=generation;
        final long started=SystemClock.elapsedRealtime();
        final Catalog.Entry activeSource=channel.sources.get(index);
        attempts++;
        message=attempts==1?"正在连接":"正在换线";failed=false;render();
        try{
            session=createEngine(new LiveEngine.Listener(){
                boolean measured;
                public void onPlaying(){
                    if(run!=generation||!foreground||paused)return;
                    if(!measured){
                        measured=true;
                        ChannelGuide.played(LiveActivity.this,activeSource,(int)(SystemClock.elapsedRealtime()-started));
                        Node.prefs(LiveActivity.this).edit().putString("lastStation",channel.id).apply();
                    }
                    automatic=false;rendering=true;message="正在播放";render();
                    if(fullscreen)setOverlay(false);
                    quiet.stable();
                }
                public void onBuffering(){
                    if(run!=generation||paused)return;
                    quiet.stop();message="正在缓冲";render();
                }
                public void onSize(int w,int h){
                    if(run!=generation||w<=0||h<=0)return;
                    videoWidth=w;videoHeight=h;fit();
                }
                public void onFailure(String reason){
                    main.post(()->{
                        if(run!=generation||!foreground)return;
                        if(LiveEngine.NETWORK_CHANGED.equals(reason)){
                            fail(reason);waitForNetwork();return;
                        }
                        if(paused||LiveEngine.AUDIO_INTERRUPTED.equals(reason)||"播放已结束".equals(reason)){
                            fail(reason);return;
                        }
                        ChannelGuide.failed(LiveActivity.this,activeSource);
                        if(attempts<channel.sources.size()){
                            playLine((line+1)%channel.sources.size());
                        }else if(automatic && fallback<Math.min(2,shown.size()-1)){
                            fallback++;
                            int next=(shown.indexOf(channel)+1)%shown.size();
                            channel=ChannelGuide.ranked(LiveActivity.this,shown.get(next));
                            attempts=0;playLine(0);
                        }else fail(reason);
                    });
                }
            });
            session.play(channel.sources.get(line).url);
        } catch(RuntimeException e){fail("此设备暂时无法启动播放器");}
    }

    void release(){
        generation++;main.removeCallbacks(hide);main.removeCallbacks(reconnect);
        quiet.stop();
        if(session!=null){session.release();session=null;}
        Node.watching=false;rendering=false;paused=false;videoHeight=videoWidth=0;
        if(stage!=null)stage.setKeepScreenOn(false);
    }
    void fail(String reason){
        release();failed=true;message=reason;render();setOverlay(true);
    }
    void render(){
        name.setText(channel==null?"选择频道":channel.name);
        String programme=channel==null||guide==null?"":guide.now(channel.name);
        String next=channel==null||guide==null?"":guide.next(channel.name);
        info.setText((channel==null?"":("线路 "+(line+1)+"/"+channel.sources.size()+"   ·   "))+message+(programme.isEmpty()?"":"  ·  "+programme)+(next.isEmpty()?"":"  /  接下来 "+next));
        star.setEnabled(channel!=null);
        star.setText(channel!=null&&ChannelGuide.favorite(this,channel.id)?"★ 已收藏":"☆ 收藏");
        star.setAlpha(channel==null?0.5f:1f);
        toggle.setText(failed?"重试":session==null||paused?"播放":"暂停");
        cover.setVisibility(rendering?View.GONE:View.VISIBLE);
        cover.invalidate();
        stage.setKeepScreenOn(session!=null&&!paused);
        if(paused||failed||!rendering)setOverlay(!fullscreen||failed||paused);
        adapter.notifyDataSetChanged();
    }

    void fit(){
        if(videoWidth<=0||videoHeight<=0||stage.getWidth()==0)return;
        int w=stage.getWidth(), h=Math.min(stage.getHeight(),Math.round(w*(float)videoHeight/videoWidth));
        w=Math.round(h*(float)videoWidth/videoHeight);
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)surface.getLayoutParams();
        if(lp.width!=w||lp.height!=h){lp.width=w;lp.height=h;surface.setLayoutParams(lp);}
    }
    void fillStage(){
        playerPane.setLayoutParams(new LinearLayout.LayoutParams(MATCH,MATCH));
        stage.setLayoutParams(new LinearLayout.LayoutParams(MATCH,MATCH));
    }
    @SuppressWarnings("deprecation")
    void setFull(boolean value){
        if(fullscreen==value)return;
        fullscreen=value;
        main.removeCallbacks(hide);
        directory.setVisibility(value?View.GONE:View.VISIBLE);
        top.setVisibility(value?View.GONE:View.VISIBLE);
        expand.setText(value?"退出":"全屏");
        if(value){
            pad(body,0,0);
            playerPane.removeView(overlay);
            stage.addView(overlay,new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM));
            fillStage();setOverlay(true);armHide();
        }else{
            stage.removeView(overlay);playerPane.addView(overlay,MATCH,WRAP);
            setOverlay(true);layoutPage();
        }
        systemBars(value);
        if(tv)(value?toggle:list).requestFocus();
    }
    @SuppressWarnings("deprecation")
    void systemBars(boolean value){
        if(Build.VERSION.SDK_INT>=30 && getWindow().getInsetsController()!=null) {
            WindowInsetsController insets=getWindow().getInsetsController();
            if(value){
                insets.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                insets.hide(WindowInsets.Type.systemBars());
            }else insets.show(WindowInsets.Type.systemBars());
        }else getWindow().getDecorView().setSystemUiVisibility(value?
            View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY:0);
    }
    void setOverlay(boolean visible){overlay.setVisibility(visible?View.VISIBLE:View.GONE);}
    void armHide(){
        main.removeCallbacks(hide);
        if(fullscreen&&rendering&&!paused)main.postDelayed(hide,4500);
    }
    @Override public void onBackPressed(){if(fullscreen)setFull(false);else super.onBackPressed();}
    void showChannels(){
        if(chooser!=null&&chooser.isShowing())return;
        if(shown.isEmpty()){setFull(false);return;}
        setOverlay(false);
        try{
            Class<?> panel=Class.forName("app.kankantv.player.VsPanel");
            chooser=(Dialog)panel.getMethod("show",LiveActivity.class).invoke(null,this);
        }catch(ReflectiveOperationException | LinkageError ex){
            // Minimal Java-only build and devices without Compose support.
            setFull(false);
            int pos=Math.max(0,shown.indexOf(channel));
            list.requestFocus();list.setSelection(pos);
        }
    }

    void quickMenu(){
        boolean linked=pairing!=null&&pairing.isOpen();
        String[] options={"频道列表","选择线路","播放 / 暂停","收藏或取消收藏",
            simple?"关闭长辈模式":"开启长辈模式 · 收藏优先", "频道来源","自动选源与回传","链接检测",
            linked?"结束手机管理":"手机扫码管理","更多功能"};
        menuBuilder().setTitle(channel==null?"看看直播":channel.name)
            .setItems(options,(d,i)->{
                switch(i){
                    case 0:showChannels();break;
                    case 1:lines();break;
                    case 2:togglePlay();break;
                    case 3:favorite();break;
                    case 4:
                        simple=!simple;
                        Node.prefs(this).edit().putBoolean("simple",simple).apply();
                        group=query="";
                        favOnly=simple&&!ChannelGuide.filter(this,all,"","",true).isEmpty();
                        applyFilter(true);
                        if(simple&&!favOnly)toast("还没有收藏，暂时显示全部频道");
                        if(!shown.isEmpty()&&!shown.contains(channel))choose(shown.get(0));
                        break;
                    case 5:scopeDialog();break;
                    case 6:automation();break;
                    case 7:openDetector();break;
                    case 8:pairPhone();break;
                    default:extras();
                }
            }).show();
    }
    void pairPhone(){
        if(pairing!=null&&pairing.isOpen()){pairing.close();toast("已结束手机管理");return;}
        pairing=new TvPairing(this,all,new TvPairing.Listener(){
            public void onSelect(Channel item){
                if(!foreground)return;
                if(!shown.contains(item)){group=query="";favOnly=false;applyFilter(false);}
                setFull(true);choose(item);
            }
            public void onFavoritesChanged(){applyFilter(false);}
            public void onImported(){release();channel=null;reload();openLast();}
        });
        pairing.show();
    }
    void automation(){
        SharedPreferences prefs=Node.prefs(this);
        boolean[] choices={prefs.getBoolean("quietChecks",true),prefs.getBoolean("communityAuto",false)};
        menuBuilder().setTitle("自动选源与回传")
            .setMultiChoiceItems(new String[]{"稳定播放时轻量检测 · 仅本机","允许自动上传检测结果到大阪"},choices,(d,i,v)->choices[i]=v)
            .setPositiveButton("保存",(d,w)->{
                boolean contains=prefs.getBoolean("communityAuto",false);
                prefs.edit().putBoolean("quietChecks",choices[0]).apply();
                if(choices[1]&&!contains){
                    menuBuilder().setTitle("单独确认境外自动回传")
                        .setMessage("接收服务：看看检测 node.example.org（日本大阪）。用于按地区汇总链接可达性，通过 HTTPS 发送列表类型、省份、运营商、地址摘要、检测时间、HTTP 状态和耗时。服务可见出口 IP，摘要可与公开链接关联。仅统计近 7 天，不发送视频、原始链接、上次频道、播放历史或 Wi-Fi 名称。可随时在本页关闭并清除待传数据，不影响观看。")
                        .setPositiveButton("同意自动回传",(dlg,j)->prefs.edit().putBoolean("communityAuto",true).apply())
                        .setNegativeButton("只留本机",null).show();
                }else if(!choices[1]&&contains){
                    prefs.edit().remove("communityAuto").apply();
                    AutoReports.clear(this);toast("已关闭社区自动回传");
                }
            }).setNegativeButton("取消",null).show();
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        int k=e.getKeyCode();
        if(k==KeyEvent.KEYCODE_DPAD_CENTER && e.getAction()==KeyEvent.ACTION_DOWN && e.getRepeatCount()==0)longConfirm=false;
        if(fullscreen && k==KeyEvent.KEYCODE_DPAD_CENTER && e.getAction()==KeyEvent.ACTION_DOWN && e.getRepeatCount()==1){
            longConfirm=true; quickMenu();return true;
        }
        if(longConfirm && k==KeyEvent.KEYCODE_DPAD_CENTER){
            if(e.getAction()==KeyEvent.ACTION_UP)longConfirm=false;
            return true;
        }
        if(k==KeyEvent.KEYCODE_MENU || k==KeyEvent.KEYCODE_SETTINGS){
            if(e.getAction()==KeyEvent.ACTION_UP)quickMenu();
            return true;
        }
        if(k>=KeyEvent.KEYCODE_0 && k<=KeyEvent.KEYCODE_9){
            if(e.getAction()==KeyEvent.ACTION_DOWN && e.getRepeatCount()==0 && number.length()<4){
                main.removeCallbacks(tuneNumber);
                number+=Integer.toString(k-KeyEvent.KEYCODE_0);
                numberBadge.setText(number);numberBadge.setVisibility(View.VISIBLE);
                main.postDelayed(tuneNumber,VsTvPlayback.confirmDelay(number.length()));
            }
            return true;
        }
        if(!number.isEmpty() && (k==KeyEvent.KEYCODE_DPAD_CENTER||k==KeyEvent.KEYCODE_ENTER||k==KeyEvent.KEYCODE_BACK)){
            if(e.getAction()==KeyEvent.ACTION_UP){
                if(k==KeyEvent.KEYCODE_BACK)clearNumber();else confirmNumber();
            }
            return true;
        }
        if(fullscreen&&e.getAction()==KeyEvent.ACTION_DOWN)armHide();
        if(fullscreen && overlay.getVisibility()!=View.VISIBLE){
            if(k==KeyEvent.KEYCODE_DPAD_LEFT||k==KeyEvent.KEYCODE_DPAD_RIGHT){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)changeLine(k==KeyEvent.KEYCODE_DPAD_LEFT?-1:1);
                return true;
            }
            if(k==KeyEvent.KEYCODE_DPAD_UP||k==KeyEvent.KEYCODE_DPAD_DOWN){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0) step(k==KeyEvent.KEYCODE_DPAD_UP?-1:1);
                return true;
            }
            if(k==KeyEvent.KEYCODE_DPAD_CENTER||k==KeyEvent.KEYCODE_ENTER){
                if(e.getAction()==KeyEvent.ACTION_UP)showChannels();
                return true;
            }
        }
        if(k==KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE||k==KeyEvent.KEYCODE_CHANNEL_UP||k==KeyEvent.KEYCODE_CHANNEL_DOWN){
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
                if(k==KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)togglePlay();
                else step(k==KeyEvent.KEYCODE_CHANNEL_UP?-1:1);
            }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    final class GuideAdapter extends BaseAdapter {
        public int getCount(){return shown.size();}
        public Channel getItem(int i){return shown.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View recycled,ViewGroup parent){
            LinearLayout row=(LinearLayout)recycled;
            if(row==null){
                row=stack(true);pad(row,12,8);
                row.addView(text("",12,MUTED,true),dp(32),dp(38));
                ImageView icon=new ImageView(LiveActivity.this);
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);icon.setPadding(0,0,dp(6),0);
                row.addView(icon,dp(48),dp(34));
                LinearLayout names=stack(false);
                names.addView(text("",16,TEXT,true));names.addView(text("",12,MUTED,false));
                grow(row,names,1);
                row.addView(text("",13,MINT,false));
            }
            Channel item=getItem(i);
            boolean playing=item==channel;
            ((TextView)row.getChildAt(0)).setText(playing?"▶":String.format(Locale.ROOT,"%02d",i+1));
            StationLogos.bind((ImageView)row.getChildAt(1),item.name,logos);
            LinearLayout names=(LinearLayout)row.getChildAt(2);
            ((TextView)names.getChildAt(0)).setText(item.name);
            String now=guide==null?"":guide.now(item.name);
            ((TextView)names.getChildAt(1)).setText(now.isEmpty()?item.group:now);
            ((TextView)row.getChildAt(3)).setText((ChannelGuide.favorite(LiveActivity.this,item.id)?"★   ":"")+item.sources.size()+" 线路");
            StateListDrawable bg=new StateListDrawable();
            GradientDrawable active=bg(0xff26514b,12);active.setStroke(dp(2),HIGHLIGHT);
            bg.addState(new int[]{android.R.attr.state_selected},active);
            bg.addState(new int[]{android.R.attr.state_pressed},active);
            bg.addState(new int[]{},bg(playing?0xff20453f:PANEL,12));
            row.setBackground(bg);
            return row;
        }
    }

    final class Cover extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        Cover(Context c){super(c);}
        @Override protected void onDraw(Canvas canvas){
            int w=getWidth(),h=getHeight();
            paint.setShader(new LinearGradient(0,0,w,h,0xff123d39,0xff0d2027,Shader.TileMode.CLAMP));
            canvas.drawRect(0,0,w,h,paint);paint.setShader(null);
            paint.setStrokeCap(Paint.Cap.ROUND);
            for(int i=0;i<79;i++){
                float x=w*(i+.5f)/79, y=h*.45f;
                float r=(float)(h*(.03+.16*Math.pow(Math.sin(i*.094),4))*(.27+.73*Math.abs(Math.cos(i*.71))));
                paint.setColor(0x4460e8b4);paint.setStrokeWidth(dp(2));canvas.drawLine(x,y-r,x,y+r,paint);
            }
            paint.setColor(MINT);float r=Math.min(dp(31),h*.2f);canvas.drawCircle(w*.5f,h*.45f,r,paint);
            paint.setColor(INK);Path triangle=new Path();
            triangle.moveTo(w*.5f-r*.26f,h*.45f-r*.42f);triangle.lineTo(w*.5f+r*.43f,h*.45f);
            triangle.lineTo(w*.5f-r*.26f,h*.45f+r*.42f);triangle.close();canvas.drawPath(triangle,paint);
            paint.setColor(TEXT);paint.setTextAlign(Paint.Align.CENTER);paint.setTextSize(dp(14));
            canvas.drawText(channel==null?"点选频道开始观看":message,w*.5f,h*.45f+r+dp(25),paint);
        }
    }
}
