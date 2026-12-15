package app.kankantv.player;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import androidx.media3.common.text.Cue;
import androidx.media3.ui.SubtitleView;
import java.util.Collections;
import java.util.List;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Lightweight player chrome. No window or animation runs over a healthy TV picture. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class PlayerStage extends FrameLayout {
    private static final int MATCH=-1, WRAP=-2;
    private static final int WHITE=PlayerStyle.PEARL, MUTED=PlayerStyle.MUTED, INK=PlayerStyle.INK;
    static final int BUFFER_HINT_MS=320;
    final LiveActivity a;
    final FrameLayout stage;
    SurfaceView surface;
    private TextureView texture;
    private SubtitleView captions;
    final LandscapeControls landscape;
    final LinearLayout heading, footer, state, transport, warningActions;
    final TextView station, subtitle, status, statusChannel, numberBadge, scope, badge;
    final ImageButton favorite, toggle, maximize, block;
    final LinearLayout undo, advanceNotice;
    final TextView retry;
    private final TextView advanceTitle, advanceCancel, remoteHint;
    private final TextView hiddenName,restore;
    private final ImageView mark;
    private LauncherIcon currentIcon;
    private float gestureX,gestureY;
    private boolean gestureConsumed;
    final WaitingIndicator spinner;
    final AmbientBackdrop backdrop;
    final ProgressBar played, syncBar;
    final LinearLayout timeline, guideButton;
    final TextView starts, ends, schedule, next;
    private final SimpleDateFormat clock=new SimpleDateFormat("HH:mm",Locale.CHINA);
    final ImageView statusIcon;
    final View shade;
    private int videoWidth,videoHeight, pendingWidth,pendingHeight;
    private float pendingRatio=1f;
    private boolean frameVisible,holding, audioOnly;
    private float pixelRatio=1f;
    private PictureMode mode=PictureMode.FIT;
    private boolean multiTouch,ignorePinch;
    private float initialSpan;
    boolean clean, browsing;
    private boolean scheduled;
    private final Runnable revealBuffer=this::showBuffer;
    private void showBuffer(){
        scheduled=false;
        if(a.foreground && a.buffering && !a.failed && !a.paused && !landscape.visible()){
            spinner.setVisibility(VISIBLE);
            state.setVisibility(VISIBLE);
        }
    }

    PlayerStage(LiveActivity a){
        super(a); this.a=a;
        backdrop=new AmbientBackdrop(this);
        PlaybackWindow.protectCutout(this);
        stage=new VideoViewport(a);addView(stage,new LayoutParams(MATCH,MATCH,Gravity.CENTER));
        addSurface();
        shade=new View(a);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{0xff181d2c,0xff0e101a,0xff151525}));
        stage.addView(shade,MATCH,MATCH);
        state=stack(false);
        state.setGravity(Gravity.CENTER);
        state.setPadding(dp(16),dp(10),dp(16),dp(10));
        state.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        spinner=new WaitingIndicator(a);
        state.addView(spinner,dp(28),dp(28));
        statusIcon=new ImageView(a);statusIcon.setColorFilter(MUTED);
        state.addView(statusIcon,dp(30),dp(30));
        statusChannel=label("",a.tv?27:21,WHITE,true);statusChannel.setPadding(0,dp(9),0,0);
        statusChannel.setGravity(Gravity.CENTER);
        statusChannel.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_BALANCED);
        state.addView(statusChannel,WRAP,WRAP);
        // The network may answer immediately or time out. Only its phase is known.
        syncBar=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        syncBar.setIndeterminate(true);
        syncBar.setIndeterminateTintList(ColorStateList.valueOf(PlayerStyle.ACCENT));
        syncBar.setBackground(round(0x33ffffff,3));
        syncBar.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        syncBar.setVisibility(GONE);
        LinearLayout.LayoutParams bar=new LinearLayout.LayoutParams(WRAP,dp(5));
        bar.setMargins(0,dp(14),0,dp(6));
        state.addView(syncBar,bar);
        status=label("",a.tv?16:14,MUTED,false);status.setPadding(0,dp(6),0,0);
        status.setGravity(Gravity.CENTER); status.setSingleLine(false);status.setMaxLines(2);
        state.addView(status,WRAP,WRAP);
        warningActions=stack(true);warningActions.setPadding(0,dp(12),0,0);
        retry=action("重试",v->a.retryCurrent());
        retry.setBackground(round(WHITE,28));
        retry.setTextColor(INK);retry.setMinWidth(dp(104));
        retry.setCompoundDrawablePadding(dp(6));
        retry.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_refresh_cw,0,0,0);
        retry.getCompoundDrawablesRelative()[0].mutate().setTint(INK);
        retry.setContentDescription("重试当前频道");
        warningActions.addView(retry);
        if(!a.tv){
            Space gap=new Space(a);warningActions.addView(gap,dp(10),1);
            warningActions.addView(action("选台",v->a.showChannels()));
        }
        state.addView(warningActions,WRAP,WRAP);
        remoteHint=label("确认键重试   ·   菜单键选台",14,MUTED,false);
        remoteHint.setPadding(0,dp(10),0,0);
        state.addView(remoteHint,WRAP,WRAP);
        stage.addView(state,new LayoutParams(WRAP,WRAP,Gravity.CENTER));
        landscape=new LandscapeControls(this);
        stage.addView(landscape,new LayoutParams(MATCH,MATCH));

        heading=stack(true);heading.setPadding(dp(16),0,dp(14),0);
        mark=new ImageView(a);
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        heading.addView(mark,dp(34),dp(34));
        scope=label(LauncherIcon.appName(a),18,WHITE,true);scope.setPadding(dp(10),0,0,0);
        scope.setGravity(Gravity.CENTER_VERTICAL);
        scope.setMinHeight(dp(48));
        scope.setOnClickListener(v->a.openDial());
        PlayerStyle.stationLabel(scope,scope);
        expand(heading,scope);
        block=icon(R.drawable.ic_hide,"屏蔽本台",true,v->a.quickHide());
        heading.addView(block);
        heading.addView(new Space(a),dp(8),1);
        heading.addView(icon(R.drawable.ic_settings,"设置",true,v->a.openPanel(LiveActivity.SETTINGS)));
        heading.addView(new Space(a),dp(8),1);
        heading.addView(icon(R.drawable.ic_menu,"打开菜单",true,v->a.quickMenu()));
        addView(heading,new LayoutParams(MATCH,dp(66),Gravity.TOP));

        footer=stack(false);
        footer.setGravity(Gravity.TOP);footer.setPadding(dp(20),dp(10),dp(20),dp(14));
        LinearLayout identification=stack(true);
        LinearLayout titles=stack(false);
        badge=label("",12,WHITE,true);badge.setGravity(Gravity.CENTER);
        badge.setPadding(dp(8),dp(3),dp(8),dp(3));
        station=label("",25,WHITE,true);
        subtitle=label("",16,MUTED,false);subtitle.setPadding(0,dp(4),0,0);
        LinearLayout title=stack(true);
        title.addView(station,new LinearLayout.LayoutParams(WRAP,WRAP));
        title.addView(new Space(a),dp(9),1);
        title.addView(badge,WRAP,WRAP);
        titles.addView(title,MATCH,WRAP);
        titles.addView(subtitle,MATCH,WRAP);
        expand(identification,titles);
        favorite=icon(R.drawable.ic_heart,"收藏",true,v->a.favorite(a.channel));
        identification.addView(favorite);
        footer.addView(identification,MATCH,WRAP);
        verticalSpace(footer,0.6f);
        timeline=stack(false);
        played=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        played.setContentDescription("当前节目进度");
        played.setMax(1000);played.setProgressTintList(ColorStateList.valueOf(WHITE));
        played.setProgressBackgroundTintList(ColorStateList.valueOf(0x45ffffff));
        timeline.addView(played,MATCH,dp(10));
        LinearLayout times=stack(true);
        starts=label("",12,MUTED,false);ends=label("",12,MUTED,false);
        times.addView(starts,WRAP,WRAP);spacer(times);times.addView(ends,WRAP,WRAP);
        timeline.addView(times,MATCH,WRAP);
        footer.addView(timeline,MATCH,WRAP);
        verticalSpace(footer,0.45f);
        transport=stack(true);transport.setGravity(Gravity.CENTER);
        transport.addView(icon(R.drawable.ic_list_video,"频道列表",false,v->a.showChannels()));
        spacer(transport);
        ImageButton previous=icon(R.drawable.ic_skip_back,"上一台，长按返回上次频道",false,v->a.step(-1));
        previous.setOnLongClickListener(v->{a.lastChannel();return true;});
        transport.addView(previous);
        spacer(transport);
        toggle=icon(R.drawable.ic_play,"播放",false,v->a.togglePlay());
        toggle.setBackground(round(WHITE,36));toggle.setColorFilter(INK);
        toggle.setPadding(dp(15),dp(15),dp(15),dp(15));
        transport.addView(toggle,dp(60),dp(60));
        spacer(transport);
        transport.addView(icon(R.drawable.ic_skip_forward,"下一台",false,v->a.step(1)));
        spacer(transport);
        transport.addView(icon(R.drawable.ic_search,"搜索频道",false,v->a.openPanel(LiveActivity.SEARCH)));
        footer.addView(transport,MATCH,dp(86));
        verticalSpace(footer,1f);
        LinearLayout bottom=stack(true);
        guideButton=stack(true);
        guideButton.setPadding(dp(14),dp(5),dp(10),dp(5));
        boolean hasGuide=AppConfig.onlineGuide(a)||AppConfig.bundledGuide(a)||GuideNow.cached(a);
        guideButton.setOnClickListener(v->{if(hasGuide)a.openPanel(LiveActivity.GUIDE);else a.showChannels();});
        ImageView calendar=new ImageView(a);calendar.setImageResource(hasGuide?R.drawable.ic_calendar_days:R.drawable.ic_list_video);
        guideButton.addView(calendar,dp(21),dp(21));
        LinearLayout guideTitles=stack(false);guideTitles.setPadding(dp(10),0,dp(4),0);
        next=label("",12,MUTED,false);schedule=label("节目单",15,WHITE,true);
        guideTitles.addView(next,MATCH,WRAP);guideTitles.addView(schedule,MATCH,WRAP);
        expand(guideButton,guideTitles);
        ImageView chevron=new ImageView(a);chevron.setImageResource(R.drawable.ic_chevron_right);
        guideButton.addView(chevron,dp(17),dp(17));
        expand(bottom,guideButton);bottom.addView(new Space(a),dp(12),1);
        maximize=icon(R.drawable.ic_maximize_2,"横屏播放，长按隐藏控制栏",true,v->a.enterLandscape());
        maximize.setOnLongClickListener(v->{clean=true;layoutMode(false);return true;});
        bottom.addView(maximize);
        footer.addView(bottom,MATCH,WRAP);
        addView(footer,new LayoutParams(MATCH,WRAP,Gravity.BOTTOM));
        numberBadge=label("",25,INK,true);
        numberBadge.setBackground(round(WHITE,24));
        numberBadge.setPadding(dp(18),dp(8),dp(18),dp(8));
        numberBadge.setVisibility(GONE);
        LayoutParams numberParams=new LayoutParams(WRAP,WRAP,Gravity.TOP|Gravity.END);
        numberParams.setMargins(dp(16),dp(16),dp(16),dp(16));
        numberBadge.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        stage.addView(numberBadge,numberParams);
        undo=stack(true);
        undo.setVisibility(GONE);
        undo.setBackground(round(0xf1252836,26));
        undo.setPadding(dp(16),dp(3),dp(6),dp(3));
        undo.setMinimumHeight(dp(54));
        hiddenName=label("",16,WHITE,true);
        hiddenName.setMaxWidth(Math.max(dp(100),getResources().getDisplayMetrics().widthPixels-dp(160)));
        undo.addView(hiddenName,WRAP,WRAP);
        undo.addView(new Space(a),dp(12),1);
        restore=label(a.tv?"返回键撤销":"撤销",16,INK,true);
        restore.setBackground(round(WHITE,24));
        restore.setPadding(dp(14),dp(5),dp(14),dp(5));restore.setMinHeight(dp(46));
        restore.setGravity(Gravity.CENTER);
        undo.addView(restore,WRAP,WRAP);
        undo.setOnClickListener(v->a.undoHide());
        undo.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        LayoutParams undoParams=new LayoutParams(WRAP,WRAP,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        undoParams.setMargins(dp(8),dp(6),dp(8),dp(10));
        stage.addView(undo,undoParams);
        advanceNotice=stack(true);
        advanceNotice.setVisibility(GONE);
        advanceNotice.setBackground(round(0xf21d202b,28));
        advanceNotice.setPadding(dp(16),dp(4),dp(5),dp(4));
        advanceTitle=label("",16,WHITE,true);
        advanceTitle.setSingleLine(false);advanceTitle.setMaxLines(2);
        advanceTitle.setPadding(0,0,dp(12),0);
        advanceNotice.addView(advanceTitle,new LinearLayout.LayoutParams(WRAP,WRAP,1f));
        advanceCancel=label(a.tv?"返回键取消":"取消",16,INK,true);
        advanceCancel.setGravity(Gravity.CENTER);
        advanceCancel.setBackground(round(WHITE,24));advanceCancel.setMinHeight(dp(48));
        advanceCancel.setPadding(dp(14),0,dp(14),0);
        advanceNotice.addView(advanceCancel,WRAP,WRAP);
        advanceNotice.setOnClickListener(v->a.advance.cancel());
        LayoutParams notice=new LayoutParams(WRAP,WRAP,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        notice.setMargins(dp(8),0,dp(8),dp(12));
        stage.addView(advanceNotice,notice);
        installGestures();
        applyReadability();
        layoutMode(false);
    }

    void showAdvance(String name,int seconds){
        advanceTitle.setText(seconds+" 秒后换到 "+name);
        if(advanceNotice.getVisibility()!=VISIBLE){
            advanceNotice.setContentDescription("即将换到"+name+"，"+(a.tv?"按返回键取消":"轻点取消"));
            advanceNotice.setVisibility(VISIBLE);
            advanceNotice.announceForAccessibility(advanceNotice.getContentDescription());
        }
        positionMessages();
    }
    void hideAdvance(){advanceNotice.setVisibility(GONE);}

    void offerUndo(String name,String nextStation){
        hiddenName.setText("已屏蔽 "+name+(a.tv&&!nextStation.isEmpty()?"  ·  现播 "+nextStation:""));
        undo.setContentDescription("已屏蔽"+name+"，"+(a.tv?"按返回键撤销":"轻点撤销"));
        undo.setVisibility(VISIBLE);
        positionMessages();
    }
    void clearUndo(){undo.setVisibility(GONE);}
    void applyReadability(){applyReadability(getResources().getConfiguration().screenWidthDp);}
    void applyReadability(int width){
        boolean large=a.simple;
        float scale=getResources().getConfiguration().fontScale;
        scope.setTextSize(large?22:18);
        station.setTextSize(large?29:25);
        subtitle.setTextSize(large?19:16);subtitle.setTextColor(large?WHITE:MUTED);
        status.setTextSize(large?20:(a.tv?16:14));status.setTextColor(large?WHITE:MUTED);
        statusChannel.setTextSize(large?30:(a.tv?27:21));
        int barWidth=a.tv?276:216;
        syncBar.getLayoutParams().width=dp(width>48?Math.min(width-48,barWidth):barWidth);
        schedule.setTextSize(large?18:15);
        // Size the pair from the two-line case even when the next slot is unknown.
        // Both controls then share the same capsule ends and vertical hit bounds.
        int lines=next.getLineHeight()+schedule.getLineHeight();
        int edgeDp=Math.max(large?60:56,(int)Math.ceil(lines/getResources().getDisplayMetrics().density)+12);
        int guideEdge=dp(edgeDp),radius=(edgeDp+1)/2;
        guideButton.setLayoutParams(new LinearLayout.LayoutParams(0,guideEdge,1f));
        maximize.setLayoutParams(new LinearLayout.LayoutParams(guideEdge,guideEdge));
        guideButton.setBackground(press(true,radius));
        maximize.setBackground(press(true,radius));
        int inset=Math.max(0,(guideEdge-dp(large?28:24))/2);
        maximize.setPadding(inset,inset,inset,inset);
        // Avoid a different fallback-font line height when the title first appears.
        subtitle.setHeight(subtitle.getLineHeight()+subtitle.getPaddingTop());
        badge.setTextSize(large?14:12);
        retry.setTextSize(large?21:17);advanceTitle.setTextSize(large?19:16);
        advanceCancel.setTextSize(large?19:16);remoteHint.setTextSize(large?18:14);
        hiddenName.setTextSize(large?19:16);restore.setTextSize(large?19:16);
        mark.setVisibility(width<350||scale>1.25f||large?GONE:VISIBLE);
        block.setVisibility(large||width<305?GONE:VISIBLE);
        int pad=dp(large?12:20);
        footer.setPadding(pad,dp(10),pad,dp(14));
        int side=large?Math.max(48,Math.min(62,(width-96)/4)):48;
        for(int i=0;i<transport.getChildCount();i++){
            View child=transport.getChildAt(i);
            if(!(child instanceof ImageButton))continue;
            int edge=child==toggle?(large?68:60):side;
            child.setLayoutParams(new LinearLayout.LayoutParams(dp(edge),dp(edge)));
        }
        landscape.readability();
        requestLayout();
    }
    private void positionMessages(){
        int width=stage.getWidth()>0?stage.getWidth():getResources().getDisplayMetrics().widthPixels;
        int reserve=dp(a.tv?240:156);
        hiddenName.setMaxWidth(Math.max(dp(80),width-reserve));
        LayoutParams u=(LayoutParams)undo.getLayoutParams(),n=(LayoutParams)numberBadge.getLayoutParams();
        int bottom=dp(landscape.visible()?72:10),top=dp(landscape.visible()?66:14);
        LayoutParams countdown=(LayoutParams)advanceNotice.getLayoutParams();
        if(countdown.bottomMargin!=bottom){countdown.bottomMargin=bottom;advanceNotice.setLayoutParams(countdown);}
        if(u.bottomMargin!=bottom){u.bottomMargin=bottom;undo.setLayoutParams(u);}
        if(n.topMargin!=top){n.topMargin=top;numberBadge.setLayoutParams(n);}
    }

    private void installGestures(){
        stage.setOnClickListener(v->{
            if(clean){clean=false;layoutMode(false);}
            else if(a.wide&&!a.tv)landscape.toggle();
            else a.showChannels();
        });
        stage.setOnLongClickListener(v->{a.quickMenu();return true;});
        GestureDetector detector=new GestureDetector(a,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent event){return true;}
            @Override public boolean onSingleTapConfirmed(MotionEvent event){return stage.performClick();}
            @Override public boolean onDoubleTap(MotionEvent event){gestureConsumed=true;a.quickMenu();return true;}
            @Override public void onLongPress(MotionEvent event){gestureConsumed=true;stage.performLongClick();}
        });
        stage.setOnTouchListener((v,e)->{
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                multiTouch=false;gestureConsumed=false;
                gestureX=e.getX();gestureY=e.getY();
            }
            if(action==MotionEvent.ACTION_POINTER_DOWN){
                if(!multiTouch){
                    // A pinch owns the entire gesture. Cancel single-finger taps, flings and long presses.
                    MotionEvent cancel=MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    detector.onTouchEvent(cancel);
                    cancel.recycle();
                    multiTouch=true;ignorePinch=false;
                    initialSpan=span(e);
                }else ignorePinch=true;
            }
            if(!multiTouch){
                if(action==MotionEvent.ACTION_UP&&!gestureConsumed&&a.chooser==null){
                    // Distance rather than fling speed: a slow swipe should work exactly once.
                    float dx=e.getX()-gestureX,dy=e.getY()-gestureY;
                    if(Math.max(Math.abs(dx),Math.abs(dy))>=dp(46)){
                        MotionEvent cancel=MotionEvent.obtain(e);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);detector.onTouchEvent(cancel);cancel.recycle();
                        if(Math.abs(dy)>Math.abs(dx)*1.15f)a.verticalTune(dy<0);
                        else if(Math.abs(dx)>Math.abs(dy)*1.15f){
                            if(gestureX<dp(34)&&dx>0)a.quickMenu();
                            else a.changeLine(dx<0?1:-1);
                        }
                        return true;
                    }
                }
                return detector.onTouchEvent(e);
            }
            if(action==MotionEvent.ACTION_POINTER_UP&&!ignorePinch&&e.getPointerCount()==2){
                ignorePinch=true;
                float delta=span(e)-initialSpan;
                if(Math.abs(delta)>=Math.max(dp(24),initialSpan*.14f))
                    a.setPicture(delta>0?PictureMode.COVER:PictureMode.FIT,true);
            }
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)multiTouch=false;
            return true;
        });
    }
    private static float span(MotionEvent e){
        return (float)Math.hypot(e.getX(0)-e.getX(1),e.getY(0)-e.getY(1));
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private GradientDrawable round(int color,int corner){
        GradientDrawable bg=new GradientDrawable();bg.setColor(color);bg.setCornerRadius(dp(corner));return bg;
    }
    private LinearLayout stack(boolean row){
        LinearLayout box=new LinearLayout(a);box.setOrientation(row?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_VERTICAL);return box;
    }
    private void expand(LinearLayout box,View v){box.addView(v,new LinearLayout.LayoutParams(0,WRAP,1f));}
    private void verticalSpace(LinearLayout box,float weight){
        box.addView(new Space(a),new LinearLayout.LayoutParams(1,0,weight));
    }
    private void spacer(LinearLayout box){expand(box,new Space(a));}
    private TextView label(String s,int size,int color,boolean bold){
        TextView t=new TextView(a);
        t.setText(s);t.setTextColor(color);t.setTextSize(size);t.setIncludeFontPadding(false);
        t.setSingleLine(true);t.setEllipsize(TextUtils.TruncateAt.END);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);return t;
    }
    private StateListDrawable press(boolean filled){return press(filled,30);}
    private StateListDrawable press(boolean filled,int radius){
        StateListDrawable d=new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_pressed},round(0x48ffffff,radius));
        d.addState(new int[]{android.R.attr.state_focused},round(0x55ffffff,radius));
        d.addState(new int[]{},round(filled?0x19ffffff:0,radius));return d;
    }
    private TextView action(String text,OnClickListener click){
        TextView t=label(text,15,WHITE,true);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(48));
        t.setBackground(press(true));t.setPadding(dp(18),dp(6),dp(18),dp(6));
        t.setOnClickListener(click);return t;
    }
    private ImageButton icon(int res,String desc,boolean filled,OnClickListener click){
        ImageButton v=new ImageButton(a);
        v.setContentDescription(desc);v.setBackground(press(filled));
        v.setImageResource(res);v.setColorFilter(WHITE);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(48),dp(48)));v.setOnClickListener(click);
        v.setPadding(dp(12),dp(12),dp(12),dp(12));return v;
    }

    int previewHeight(){
        int width=getWidth()-getPaddingLeft()-getPaddingRight();
        int height=getHeight()-getPaddingTop()-getPaddingBottom();
        if(width<=0||height<=0){
            width=getResources().getDisplayMetrics().widthPixels;
            height=getResources().getDisplayMetrics().heightPixels;
        }
        return Math.min(width*9/16,height/3);
    }
    void layoutMode(boolean panel){
        mode=a.pictureMode();
        browsing=panel;
        if(panel||!a.wide)landscape.clear();
        stage.setContentDescription(a.wide&&!a.tv?"轻点显示播放控制，长按打开菜单，双指缩放画面":
            "轻点选台，长按打开菜单，双指缩放画面");
        if(a.wide){clean=false;setBackgroundColor(Color.BLACK);}
        else if(getBackground() instanceof android.graphics.drawable.ColorDrawable)backdrop.reset();
        boolean portrait=!a.wide&&!clean&&!panel;
        heading.setVisibility(portrait?VISIBLE:GONE);footer.setVisibility(portrait?VISIBLE:GONE);
        requestLayout();
        update();
    }
    @Override protected void onMeasure(int ws,int hs){
        super.onMeasure(ws,hs);
        int w=getMeasuredWidth()-getPaddingLeft()-getPaddingRight();
        int h=getMeasuredHeight()-getPaddingTop()-getPaddingBottom();
        if(w<=0||h<=0)return;
        boolean picture=!a.wide&&browsing;
        boolean portrait=!a.wide&&!clean&&!browsing;
        int top=portrait?heading.getMeasuredHeight():0;
        int bottom=portrait?footer.getMeasuredHeight():0;
        if(portrait){
            // Allocate the spare space to programme information and controls
            // instead of leaving two large empty bands around a 16:9 stream.
            int target=Math.min(dp(415),Math.round(h*.46f));
            bottom=Math.max(bottom,Math.min(target,h-top-w*9/16));
            footer.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(bottom,MeasureSpec.EXACTLY));
        }
        int height=picture?Math.min(w*9/16,h/3):Math.max(1,h-top-bottom);
        LayoutParams lp=(LayoutParams)stage.getLayoutParams();
        lp.gravity=Gravity.TOP;lp.topMargin=top;
        stage.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY));
    }
    private void addSurface(){
        surface=new SurfaceView(a);
        stage.addView(surface,0,new LayoutParams(MATCH,MATCH,Gravity.CENTER));
        surface.getHolder().addCallback(new SurfaceHolder.Callback(){
            public void surfaceCreated(SurfaceHolder holder){}
            public void surfaceChanged(SurfaceHolder holder,int format,int w,int h){}
            public void surfaceDestroyed(SurfaceHolder holder){if(!usingTexture() && surface.getHolder()==holder)discardPicture();}
        });
    }

    // CPU-written buffers can keep the native window connected after FFmpeg
    // exits. Replace only that output, leaving the controls and menu intact.
    View replaceDecoderOutput(){
        discardPicture();
        if(usingTexture()){
            stage.removeView(texture);
            texture=null;
            useTexture(true);
        }else{
            stage.removeView(surface);
            addSurface();
            refreshPicture();
        }
        return videoOutput();
    }

    boolean usingTexture(){return texture!=null;}
    View videoOutput(){return texture==null?surface:texture;}

    /** Switch after retiring the old decoder. Never bind two players or sample protected buffers. */
    void useTexture(boolean enabled){
        if(enabled==usingTexture())return;
        discardPicture();
        if(enabled){
            TextureView next=new TextureView(a);
            next.setOpaque(true);
            texture=next;
            surface.setVisibility(GONE);
            stage.addView(next,0,new LayoutParams(MATCH,MATCH,Gravity.CENTER));
        }else{
            stage.removeView(texture);
            texture=null;
            surface.setVisibility(VISIBLE);
        }
        refreshPicture();
    }

    // The caption layer belongs to the visible video viewport. Cropping the
    // picture must not crop text off the edges or move the phone's controls.
    void cues(List<Cue> values){
        if(values.isEmpty()){
            if(captions!=null){
                captions.setCues(Collections.emptyList());
                captions.setVisibility(GONE);
            }
            return;
        }
        if(captions==null){
            captions=new SubtitleView(a);
            captions.setUserDefaultStyle();
            captions.setUserDefaultTextSize();
            captions.setFocusable(false);
            captions.setClickable(false);
            // Keep captions above the video but below buffering and controls.
            stage.addView(captions,stage.indexOfChild(shade),new LayoutParams(MATCH,MATCH,Gravity.CENTER));
        }
        captions.setVisibility(VISIBLE);
        captions.setCues(values);
    }
    void clearCaptions(){cues(Collections.emptyList());}

    void sizeVideo(int w,int h){sizeVideo(w,h,1f);}
    void sizeVideo(int w,int h,float par){
        if(holding){pendingWidth=w;pendingHeight=h;pendingRatio=par;return;}
        videoWidth=w;videoHeight=h;pixelRatio=par;
        refreshPicture();
    }
    // Let an unchanged video output retain its last buffer. No frame capture or second decoder.
    void holdPicture(){
        holding=frameVisible;
        pendingWidth=pendingHeight=0;
        pendingRatio=1f;
    }
    void discardPicture(){
        frameVisible=holding=audioOnly=false;
        pendingWidth=pendingHeight=videoWidth=videoHeight=0;
        pixelRatio=pendingRatio=1f;
        shade.setVisibility(VISIBLE);
    }
    void output(boolean video){
        if(!video){discardPicture();audioOnly=true;return;}
        audioOnly=false;
        if(holding){
            // Some decoders resume without another size event. Do not stretch that first frame.
            if(pendingWidth>0 && pendingHeight>0){
                videoWidth=pendingWidth;videoHeight=pendingHeight;pixelRatio=pendingRatio;
            }
            holding=false;
            refreshPicture();
        }
        frameVisible=true;
    }
    void refreshPicture(){
        mode=a.pictureMode();
        stage.requestLayout();
    }
    String resolution(){
        return videoWidth>0&&videoHeight>0?videoWidth+" × "+videoHeight:"";
    }
    /** Measure the existing surface inside the active viewport, including the portrait channel preview. */
    private final class VideoViewport extends FrameLayout {
        VideoViewport(LiveActivity context){
            super(context);
            setClipChildren(true);
            setClipToPadding(true);
        }
        @Override protected void onMeasure(int ws,int hs){
            int w=MeasureSpec.getSize(ws),h=MeasureSpec.getSize(hs);
            LayoutParams lp=(LayoutParams)videoOutput().getLayoutParams();
            if(w>0&&h>0&&videoWidth>0&&videoHeight>0){
                PictureMode.Size size=mode.measure(w,h,videoWidth,videoHeight,pixelRatio);
                lp.width=size.width;lp.height=size.height;
            }else{
                lp.width=MATCH;lp.height=MATCH;
            }
            if(captions!=null && captions.getVisibility()==VISIBLE){
                LayoutParams text=(LayoutParams)captions.getLayoutParams();
                text.width=lp.width>0?Math.min(w,lp.width):MATCH;
                text.height=lp.height>0?Math.min(h,lp.height):MATCH;
            }
            // FrameLayout centers oversized children. Ordinary size changes leave the decoder and output attached.
            super.onMeasure(ws,hs);
        }
    }
    void announce(int position,String stationName){
        if(landscape.visible())return;
        numberBadge.setTextSize(a.simple?28:20);
        numberBadge.setMaxWidth(Math.max(dp(120),getWidth()-dp(60)));
        numberBadge.setText(position+"    "+stationName);
        numberBadge.setVisibility(VISIBLE);
    }
    void announceLine(String text){
        numberBadge.setTextSize(a.simple?23:16);
        numberBadge.setMaxWidth(Math.max(dp(120),getWidth()-dp(44)));
        numberBadge.setText(text);
        numberBadge.setVisibility(VISIBLE);
    }
    void previewNumber(String digits,String name){
        showNumber(name.isEmpty()?digits:digits+"   "+name);
    }
    void showNumber(String number){
        numberBadge.setMaxWidth(Math.max(dp(120),getWidth()-dp(44)));
        numberBadge.setTextSize(a.simple?32:25);
        numberBadge.setText(number);
        numberBadge.setVisibility(number.isEmpty()?GONE:VISIBLE);
    }
    private void syncProgress(boolean show){
        if(show==(syncBar.getVisibility()==VISIBLE))return;
        syncBar.setVisibility(show?VISIBLE:GONE);
        statusChannel.setSingleLine(!show);
        if(show)statusChannel.setMaxLines(2);
    }
    void stop(boolean keepPicture){
        clearCaptions();
        landscape.clear();
        setKeepScreenOn(false);
        if(keepPicture && frameVisible)holdPicture();
        else {
            discardPicture();
            backdrop.reset();if(a.wide)setBackgroundColor(Color.BLACK);
        }
        scheduled=false;a.main.removeCallbacks(revealBuffer);
        syncProgress(false);
        spinner.setVisibility(GONE);state.setVisibility(GONE);
    }
    private void updateSchedule(){
        long now=System.currentTimeMillis();
        GuideNow.Slot current=null,later=null;
        if(a.guide!=null && a.channel!=null)for(GuideNow.Slot slot:a.guide.programmes(a.channel.guideName(a.guide),now)){
            if(slot.start<=now && slot.end>now)current=slot;
            if(slot.start>now){later=slot;break;}
        }
        // Keep the footer geometry independent of guide availability. On short
        // screens omit the row for every channel, including ones with XMLTV data.
        subtitle.setText(current==null?"":current.title);
        subtitle.setVisibility(current==null?INVISIBLE:VISIBLE);
        boolean room=getResources().getConfiguration().screenHeightDp>=590;
        timeline.setVisibility(!room?GONE:current==null?INVISIBLE:VISIBLE);
        if(room && current!=null){
            starts.setText(clock.format(new Date(current.start)));
            ends.setText(clock.format(new Date(current.end)));
            played.setProgress((int)((now-current.start)*1000/(current.end-current.start)));
        }else{
            starts.setText("");ends.setText("");played.setProgress(0);
        }
        next.setVisibility(later==null?GONE:VISIBLE);
        next.setText(later==null?"":"接下来   "+clock.format(new Date(later.start)));
        boolean guideAvailable=AppConfig.onlineGuide(a)||AppConfig.bundledGuide(a)||a.guide!=null;
        schedule.setText(later!=null?later.title:guideAvailable?"节目单":"直播频道");
        guideButton.setContentDescription(later!=null?"节目单，"+next.getText()+" "+later.title:schedule.getText());
    }
    void update(){
        boolean portrait=!a.wide&&!clean&&!browsing;
        boolean present=a.channel!=null;
        boolean syncing=a.openingCatalog&&a.foreground&&!present&&a.session==null&&
            !a.rendering&&!a.failed&&!a.paused&&!a.waiting;
        boolean saved=present&&ChannelGuide.favorite(a,a.channel);
        String name=present?a.channel.name:LauncherIcon.appName(a);
        LauncherIcon icon=LauncherIcon.current(a);
        if(currentIcon!=icon){
            mark.setBackground(round(icon.paper,8));
            mark.setImageResource(icon.artwork);
            currentIcon=icon;
        }
        int position=a.stationNumber(a.channel);
        scope.setText(position>0?"第 "+position+" 台":present?"数字选台":LauncherIcon.appName(a));
        scope.setContentDescription(position>0?"第 "+position+" 台，数字选台":"数字选台");
        scope.setEnabled(!a.shown.isEmpty());
        block.setEnabled(present);
        block.setContentDescription(present?"屏蔽本台 "+name:"屏蔽本台");
        station.setText(syncing?"频道列表":name);
        badge.setText(syncing?"同步中":a.paused?"暂停":a.failed?(a.waiting?"离线":"不可用"):a.buffering?(a.rendering?"缓冲":"连接中"):"直播");
        badge.setBackground(round(a.rendering&&!a.paused&&!a.buffering?0xffd02947:0x30ffffff,7));
        // Reserve only the actual label and touch target. Large type must still show the channel number.
        int titleRoom=getResources().getDisplayMetrics().widthPixels-footer.getPaddingLeft()-footer.getPaddingRight()
            -dp(48+9+6)-badge.getPaddingLeft()-badge.getPaddingRight()
            -(int)Math.ceil(badge.getPaint().measureText(badge.getText().toString()));
        station.setMaxWidth(Math.max(dp(80),titleRoom));
        if(portrait)updateSchedule();
        backdrop.consider();
        favorite.setEnabled(present);
        favorite.setContentDescription(saved?"取消收藏":"收藏");
        favorite.setImageResource(saved?R.drawable.ic_heart_filled:R.drawable.ic_heart);
        favorite.setColorFilter(saved?PlayerStyle.HEART:WHITE);
        boolean play=a.paused||a.session==null;
        toggle.setImageResource(a.failed?R.drawable.ic_refresh_cw:play?R.drawable.ic_play:R.drawable.ic_pause);
        toggle.setContentDescription(a.failed?"重试":play?"播放":"暂停");
        setKeepScreenOn(a.session!=null&&!a.paused);
        boolean rebuffer=a.rendering&&a.buffering;
        shade.setVisibility(frameVisible?GONE:VISIBLE);
        syncProgress(syncing);
        if(syncing){
            statusChannel.setText(a.firstCatalogSync?"首次安装，正在同步频道":"正在准备频道");
            statusChannel.setVisibility(VISIBLE);
            status.setText(a.areaResolving?"正在识别地区":"正在加载本地频道");
        }else{
            statusChannel.setText(name);
            statusChannel.setVisibility(!present||rebuffer||(portrait&&!holding)||(!a.wide&&browsing&&!holding)?GONE:VISIBLE);
            status.setText(a.waiting?(a.tv?"网络断开，恢复后自动重试":"Wi-Fi 已断开，恢复后自动重试"):
                audioOnly&&!a.paused&&!a.buffering?"正在播放音频":a.message);
        }
        statusIcon.setVisibility(!syncing&&(a.failed||a.paused||audioOnly)?VISIBLE:GONE);
        statusIcon.setImageResource(a.paused?R.drawable.ic_pause:a.waiting?R.drawable.ic_wifi_off:
            a.failed?R.drawable.ic_circle_alert:R.drawable.ic_volume_2);
        boolean canRetry=a.failed&&!browsing&&present;
        warningActions.setVisibility(canRetry?VISIBLE:GONE);
        remoteHint.setVisibility(canRetry&&a.tv?VISIBLE:GONE);
        state.setBackground(rebuffer||holding||a.paused?round(0xd9181921,22):null);
        landscape.refresh();
        positionMessages();
        if(landscape.visible()){
            scheduled=false;a.main.removeCallbacks(revealBuffer);
            spinner.setVisibility(GONE);state.setVisibility(GONE);
        }else if(a.buffering&&!syncing){
            if(!scheduled&&spinner.getVisibility()!=VISIBLE){
                scheduled=true;state.setVisibility(GONE);
                a.main.postDelayed(revealBuffer,BUFFER_HINT_MS);
            }
        }else{
            scheduled=false;a.main.removeCallbacks(revealBuffer);
            spinner.setVisibility(GONE);
            state.setVisibility(syncing||a.failed||a.paused||audioOnly?VISIBLE:GONE);
        }
    }
}
