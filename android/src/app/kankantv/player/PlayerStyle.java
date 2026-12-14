package app.kankantv.player;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;

/** Playback, menus and system dialogs share these colors and target sizes. */
final class PlayerStyle {
    static final int BG=0xff090a0f, SURFACE=0xff22242f, CONTROL=0xff363945;
    static final int PEARL=0xfffafaff, INK=0xff14151c, MUTED=0xffbfc1ce, ACCENT=0xff93c5ff;
    static final int HEART=0xffff7381, PRESSED=0xffd8dceb, ON=0xff2788f6, OFF=0xff676a78;
    static final int TARGET=48, PANEL_RADIUS=24;
    private static final int[][] STATES={{-android.R.attr.state_enabled},{android.R.attr.state_pressed},
            {android.R.attr.state_focused},{}};
    private PlayerStyle(){}

    static int dp(Context c,int n){return Math.round(n*c.getResources().getDisplayMetrics().density);}

    static GradientDrawable round(Context c,int color,int radiusDp){
        GradientDrawable surface=new GradientDrawable();
        surface.setColor(color);
        surface.setCornerRadius(dp(c,radiusDp));
        return surface;
    }

    static Button button(Context c,String text,boolean primary,boolean quiet,int size){
        Button result=new Button(c);
        result.setId(View.generateViewId());
        result.setText(text);
        result.setTextSize(size);
        result.setAllCaps(false);
        result.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        result.setLetterSpacing(0);
        result.setGravity(Gravity.CENTER);
        result.setMinHeight(dp(c,size>=18?56:TARGET));
        result.setMinWidth(0);result.setMinimumWidth(0);
        result.setStateListAnimator(null);result.setFocusable(true);
        GradientDrawable focus=round(c,PEARL,28);
        focus.setStroke(dp(c,2),ACCENT);
        StateListDrawable state=new StateListDrawable();
        state.addState(STATES[0],round(c,CONTROL,28));
        state.addState(STATES[1],round(c,PRESSED,28));
        state.addState(STATES[2],focus);
        state.addState(STATES[3],round(c,quiet?Color.TRANSPARENT:primary?PEARL:CONTROL,28));
        result.setBackground(state);
        result.setTextColor(new ColorStateList(STATES,new int[]{MUTED,INK,INK,quiet?ACCENT:primary?INK:PEARL}));
        int pad=dp(c,8);
        result.setPadding(pad,dp(c,6),pad,dp(c,6));
        return result;
    }

    /** Keep the full dial hit area transparent, even when the remote leaves touch mode. */
    static void stationLabel(View target,TextView title){
        if(android.os.Build.VERSION.SDK_INT>=26)target.setDefaultFocusHighlightEnabled(false);
        if(target!=title)title.setDuplicateParentStateEnabled(true);
        title.setTextColor(new ColorStateList(new int[][]{
            {android.R.attr.state_pressed},{android.R.attr.state_focused},{}
        },new int[]{PRESSED,ACCENT,PEARL}));
    }

    static void field(EditText input){
        Context c=input.getContext();
        StateListDrawable state=new StateListDrawable();
        GradientDrawable focus=round(c,CONTROL,18);
        focus.setStroke(dp(c,2),ACCENT);
        state.addState(STATES[2],focus);
        state.addState(STATES[3],round(c,CONTROL,18));
        input.setBackground(state);
        input.setTextColor(PEARL);input.setHintTextColor(MUTED);
        input.setPadding(dp(c,14),dp(c,10),dp(c,14),dp(c,10));
    }

    static void switchStyle(Switch toggle){
        Context c=toggle.getContext();
        // Keep the thumb inset on all four sides, including white TV focus.
        StateListDrawable track=new StateListDrawable(){
            @Override public boolean getPadding(android.graphics.Rect out){
                int edge=dp(c,3);
                out.set(edge,edge,edge,edge);
                return true;
            }
        };
        for(boolean active:new boolean[]{true,false}){
            GradientDrawable bg=round(c,active?ON:OFF,14);
            bg.setSize(dp(c,38),dp(c,23));
            track.addState(active?new int[]{android.R.attr.state_checked}:new int[]{},bg);
        }
        GradientDrawable thumb=round(c,PEARL,10);
        thumb.setSize(dp(c,17),dp(c,17));
        toggle.setTrackTintList(null);toggle.setThumbTintList(null);
        toggle.setTrackDrawable(track);
        toggle.setThumbDrawable(new android.graphics.drawable.InsetDrawable(thumb,dp(c,3)));
        toggle.setSwitchMinWidth(dp(c,38));
        toggle.setSplitTrack(false);toggle.setShowText(false);
        toggle.setMinHeight(dp(c,52));toggle.setSwitchPadding(dp(c,10));
        toggle.setTextColor(new ColorStateList(STATES,new int[]{MUTED,INK,INK,PEARL}));
        StateListDrawable focus=new StateListDrawable();
        focus.addState(STATES[1],round(c,PRESSED,24));
        focus.addState(STATES[2],round(c,PEARL,24));
        focus.addState(STATES[3],round(c,Color.TRANSPARENT,24));
        toggle.setBackground(focus);
        toggle.setPadding(dp(c,10),dp(c,5),dp(c,10),dp(c,5));
    }
}
