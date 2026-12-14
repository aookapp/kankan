package app.kankantv.player;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.*;
import app.kankantv.player.ChannelGuide.Channel;

/** Touch controls stay in the video window. Opening them never resizes the surface. */
final class LandscapeControls extends FrameLayout {
    static final long TIMEOUT=4000;
    private static final int MATCH=-1, WRAP=-2, WHITE=PlayerStyle.PEARL;
    private final PlayerStage host;
    private final LiveActivity a;
    private final TextView title,detail,lines;
    private final ImageButton favorite,block;
    final TextView exit;
    final ImageButton toggle;
    private final Runnable idle=this::timeOut;
    private void timeOut(){if(!a.paused)hide();}

    LandscapeControls(PlayerStage player){
        super(player.getContext());
        host=player;a=player.a;
        setVisibility(GONE);
        setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{0xc8090b14,0x32090b14,0x23090b14,0x39090b14,0xdd090b14}));

        LinearLayout top=row();
        top.setPadding(dp(16),dp(8),dp(16),0);
        top.addView(icon(R.drawable.ic_chevron_left,"返回竖屏",v->a.exitLandscape()));
        LinearLayout info=new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);info.setPadding(dp(10),0,dp(10),0);
        title=label(19,true);detail=label(13,false);
        detail.setTextColor(0xffe2e3eb);
        info.addView(title,MATCH,WRAP);info.addView(detail,MATCH,WRAP);
        info.setMinimumHeight(dp(48));info.setGravity(Gravity.CENTER_VERTICAL);
        info.setOnClickListener(v->a.openDial());
        PlayerStyle.stationLabel(info,title);
        top.addView(info,new LinearLayout.LayoutParams(0,WRAP,1f));
        block=icon(R.drawable.ic_hide,"屏蔽本台",v->a.quickHide());
        top.addView(block);
        gap(top,8);
        favorite=icon(R.drawable.ic_heart,"收藏",v->{a.favorite(a.channel);touch();});
        top.addView(favorite);
        gap(top,8);
        top.addView(icon(R.drawable.ic_settings,"设置",v->a.openPanel(LiveActivity.SETTINGS)));
        gap(top,8);
        top.addView(icon(R.drawable.ic_menu,"打开菜单",v->a.quickMenu()));
        addView(top,new LayoutParams(MATCH,WRAP,Gravity.TOP));

        LinearLayout center=row();
        ImageButton previous=icon(R.drawable.ic_skip_back,"上一台，长按返回上次频道",v->{a.step(-1);reveal();});
        previous.setOnLongClickListener(v->{a.lastChannel();reveal();return true;});
        center.addView(previous);
        gap(center,32);
        toggle=icon(R.drawable.ic_pause,"暂停",v->{a.togglePlay();reveal();});
        toggle.setBackground(control(true));toggle.setColorFilter(PlayerStyle.INK);
        toggle.setPadding(dp(17),dp(17),dp(17),dp(17));
        center.addView(toggle,dp(68),dp(68));
        gap(center,32);
        center.addView(icon(R.drawable.ic_skip_forward,"下一台",v->{a.step(1);reveal();}));
        addView(center,new LayoutParams(WRAP,WRAP,Gravity.CENTER));

        LinearLayout bottom=row();
        bottom.setPadding(dp(18),0,dp(18),dp(12));
        bottom.addView(chip("频道",R.drawable.ic_list_video,v->a.showChannels()));
        gap(bottom,8);
        lines=chip("线路",R.drawable.ic_route,v->a.openPanel(LiveActivity.LINES));
        bottom.addView(lines);
        bottom.addView(new Space(a),new LinearLayout.LayoutParams(0,1,1f));
        exit=chip("退出全屏",R.drawable.ic_minimize_2,v->a.exitLandscape());
        bottom.addView(exit);
        addView(bottom,new LayoutParams(MATCH,WRAP,Gravity.BOTTOM));
    }

    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private LinearLayout row(){
        LinearLayout row=new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }
    private void gap(LinearLayout row,int width){row.addView(new Space(a),dp(width),1);}
    private GradientDrawable capsule(int color){
        GradientDrawable shape=new GradientDrawable();shape.setColor(color);shape.setCornerRadius(dp(40));
        shape.setStroke(dp(1),0x29ffffff);
        return shape;
    }
    private StateListDrawable control(boolean primary){
        StateListDrawable state=new StateListDrawable();
        state.addState(new int[]{android.R.attr.state_pressed},capsule(primary?PlayerStyle.PRESSED:0xce404458));
        state.addState(new int[]{android.R.attr.state_focused},capsule(primary?0xffddedff:0xef505a77));
        state.addState(new int[]{},capsule(primary?WHITE:0x99272a37));
        return state;
    }
    private TextView label(int size,boolean bold){
        TextView text=new TextView(a);text.setTextSize(size);text.setTextColor(WHITE);
        text.setSingleLine(true);text.setEllipsize(TextUtils.TruncateAt.END);text.setIncludeFontPadding(false);
        if(bold)text.setTypeface(Typeface.DEFAULT_BOLD);
        return text;
    }
    private ImageButton icon(int resource,String name,OnClickListener action){
        ImageButton icon=new ImageButton(a);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(48),dp(48)));
        icon.setPadding(dp(12),dp(12),dp(12),dp(12));
        icon.setBackground(control(false));icon.setImageResource(resource);icon.setColorFilter(WHITE);
        icon.setContentDescription(name);icon.setOnClickListener(action);
        return icon;
    }
    private TextView chip(String label,int icon,OnClickListener action){
        TextView chip=label(15,true);
        chip.setText(label);chip.setGravity(Gravity.CENTER);chip.setBackground(control(false));
        chip.setMinHeight(dp(48));chip.setPadding(dp(14),0,dp(14),0);
        chip.setCompoundDrawablePadding(dp(7));
        chip.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,0,0,0);
        chip.setOnClickListener(action);
        return chip;
    }

    void readability(){
        title.setTextSize(a.simple?23:19);detail.setTextSize(a.simple?17:13);
        int edge=dp(a.simple?80:68);
        toggle.setLayoutParams(new LinearLayout.LayoutParams(edge,edge));
        lines.setTextSize(a.simple?17:15);
        exit.setTextSize(a.simple?17:15);
        if(visible())touch();
    }
    boolean visible(){return getVisibility()==VISIBLE;}
    void touch(){
        a.main.removeCallbacks(idle);
        if(visible()&&!a.paused)a.main.postDelayed(idle,a.simple?8500L:TIMEOUT);
    }
    void hide(){
        a.main.removeCallbacks(idle);
        if(visible()){
            setVisibility(GONE);
            host.update();
        }
    }
    void clear(){
        a.main.removeCallbacks(idle);
        setVisibility(GONE);
    }
    void toggle(){
        if(visible()&&!a.paused)hide();else reveal();
    }
    void reveal(){
        if(!a.canView()||a.tv||!a.wide||host.browsing)return;
        setVisibility(VISIBLE);host.update();touch();
    }
    void refresh(){
        if(!a.wide||a.tv||host.browsing||!a.foreground){clear();return;}
        if(a.paused&&!visible())setVisibility(VISIBLE);
        if(!visible())return;
        boolean playing=!a.paused&&a.session!=null;
        Channel ch=a.channel;
        int position=a.stationNumber(ch);
        title.setText(ch==null?LauncherIcon.appName(a):(position>0?position+"    ":"")+ch.name);
        block.setVisibility(ch!=null&&!a.simple?VISIBLE:GONE);
        block.setContentDescription(ch==null?"屏蔽本台":"屏蔽本台 "+ch.name);
        String subtitle=a.paused?"已暂停 · 继续播放将回到直播":a.failed||a.buffering?a.message:
            a.guide!=null&&ch!=null?a.guide.now(ch.guideName(a.guide)):"";
        if(subtitle.isEmpty())subtitle=a.videoDescription();
        detail.setText(subtitle);detail.setVisibility(subtitle.isEmpty()?GONE:VISIBLE);
        favorite.setVisibility(ch==null?GONE:VISIBLE);
        boolean saved=ch!=null&&ChannelGuide.favorite(a,ch);
        favorite.setImageResource(saved?R.drawable.ic_heart_filled:R.drawable.ic_heart);
        favorite.setColorFilter(saved?PlayerStyle.HEART:WHITE);
        favorite.setContentDescription(saved?"取消收藏":"收藏");
        toggle.setContentDescription(a.failed?"重试":playing?"暂停":"播放");
        toggle.setImageResource(a.failed?R.drawable.ic_refresh_cw:playing?R.drawable.ic_pause:R.drawable.ic_play);
        boolean alternate=ch!=null&&ch.sources.size()>1;
        lines.setVisibility(alternate?VISIBLE:GONE);
        if(alternate){
            lines.setText(a.lineLabel());
            lines.setContentDescription("切换线路，"+a.lineLabel());
        }
    }
}
