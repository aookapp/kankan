package app.kankantv.player;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.view.View;
import android.view.Gravity;
import android.widget.*;
import java.lang.ref.WeakReference;

/** The bundled edition discloses network matching and quality reports on its single start action. */
final class Terms {
    static final int VERSION=1;
    static final String SCOPE="terms.scope", REVIEW="terms.version", TEST="terms.measure", GEO="terms.geo";
    private static final String REGION_REVIEW="terms.regionReviewed";
    private static WeakReference<AlertDialog> shown=new WeakReference<>(null);
    private Terms(){}

    static boolean ready(Context c){
        SharedPreferences p=Node.prefs(c);
        return p.getInt(REVIEW,0)==VERSION&&AppConfig.consentScope(c).equals(p.getString(SCOPE,""));
    }
    static boolean testing(Context c){return ready(c)&&Node.prefs(c).getBoolean(TEST,false);}
    static boolean online(Context c){
        return ready(c)&&!AppConfig.service(c).isEmpty()&&Node.prefs(c).getBoolean(GEO,false);
    }
    // On older builds the IP box was off even when the viewer pressed the main button.
    // Keep manual regions, explicit switches and imported lists. A prior unchecked
    // box is not an agreement: explain the new default once, before the first lookup.
    static boolean reviewRegion(Context c){
        if(!AppConfig.autoRegion(c)||!ready(c)||online(c))return false;
        SharedPreferences p=Node.prefs(c);
        return !p.contains(REGION_REVIEW) && !p.contains(Regional.AUTO) && !p.getBoolean("located",false)
                && "00".equals(Node.region(c)) && !p.contains("source") && !p.contains("pinned.import")
                && "all".equals(Node.profile(c));
    }
    static void enableRegion(Context c){
        if(ready(c) && AppConfig.autoRegion(c))
            Node.prefs(c).edit().putBoolean(GEO,true).putBoolean(REGION_REVIEW,true).apply();
    }
    static void choose(Context c, boolean testing,boolean identify){
        SharedPreferences p=Node.prefs(c);
        boolean reset=!ready(c);
        boolean geo=identify&&!AppConfig.service(c).isEmpty();
        SharedPreferences.Editor edit=p.edit().putInt(REVIEW,VERSION).putString(SCOPE,AppConfig.consentScope(c))
            .putBoolean(TEST,testing).putBoolean(GEO,geo);
        if(AppConfig.autoRegion(c))edit.putBoolean(REGION_REVIEW,true);
        if(!geo){
            Regional.invalidate();
            if(p.getBoolean(Regional.AUTO,false)){
                edit.remove("region").remove("carrier").remove("located");
            }
        }
        if(reset||!testing){
            ReportSync.revoke(edit);
        }
        if(reset||!testing||!Terms.testing(c))edit.putBoolean("quietChecks",testing);
        edit.apply();
        if(reset||!testing){
            NearbyQuality.forget();
            Node.cancel();
            AutoReports.clear(c);
            MonitorJob.schedule(c,false);
        }
    }

    static String text(Context c) {
        String message="播放器永久免费，无需购买或付费激活。\n\n请只播放有权观看的内容。播放会消耗流量，画质取决于节目来源和网络。"
            +"\n\n本机测速会在播放稳定后帮你选线。";
        if(!AppConfig.service(c).isEmpty()){
            message+="\n\n共享时自动上传线路摘要、地区、运营商、检测时间和响应结果。服务可见 IP，不上传观看记录。";
            if(ready(c))message+="\n社区服务位于"+AppConfig.location(c)+"。可在网络检测中随时关闭共享。";
        }
        if(!AppConfig.updateBase(c).isEmpty())message+="\n\n更新由你确认安装。";
        return message;
    }

    private static int dp(Context c,int n){return Math.round(n*c.getResources().getDisplayMetrics().density);}
    // Keep actions in one row only if their actual labels fit at the selected font scale.
    private static final class Choices extends LinearLayout {
        Choices(Context c){super(c);setBaselineAligned(false);}
        @Override protected void onMeasure(int ws,int hs){
            int count=getChildCount(),gap=dp(getContext(),8);
            int[] widths=new int[count];
            int required=(count-1)*gap;
            for(int i=0;i<count;i++){
                Button b=(Button)getChildAt(i);
                widths[i]=(int)Math.ceil(b.getPaint().measureText(b.getText().toString()))+dp(getContext(),25);
                required+=widths[i];
            }
            boolean row=MeasureSpec.getSize(ws)>=required;
            setOrientation(row?HORIZONTAL:VERTICAL);
            for(int i=0;i<count;i++){
                Button b=(Button)getChildAt(i);
                LayoutParams lp=(LayoutParams)b.getLayoutParams();
                lp.width=row?widths[i]:-1;lp.weight=row?1f:0;
                lp.leftMargin=row&&i>0?gap:0;
                lp.topMargin=!row&&i>0?gap:0;
            }
            super.onMeasure(ws,hs);
        }
    }
    static void show(LiveActivity a){
        AlertDialog previous=shown.get();
        if(previous!=null && previous.isShowing() && previous.getOwnerActivity()==a)return;
        if(a.isDestroyed()||a.isFinishing())return;
        boolean first=!ready(a)||reviewRegion(a);
        boolean automatic=AppConfig.autoRegion(a);
        boolean simpleStart=first&&automatic;
        // Keep choices reachable even on a short TV. Only the explanatory text scrolls.
        LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);
        int pad=dp(a,18);
        body.setPadding(pad,dp(a,8),pad,dp(a,16));
        LinearLayout header=new LinearLayout(a);
        header.setGravity(Gravity.CENTER_VERTICAL);header.setBaselineAligned(false);
        TextView title=new TextView(a);
        title.setText("使用须知");title.setTextSize(a.simple?23:20);title.setTextColor(PlayerStyle.PEARL);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1f));
        Button exit=PlayerStyle.button(a,first?"退出":"取消",false,true,15);
        exit.setMinWidth(dp(a,56));
        header.addView(exit,-2,-2);body.addView(header,-1,-2);
        ScrollView scroll=new ScrollView(a);
        LinearLayout details=new LinearLayout(a);details.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(details,-1,-2);
        body.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1f));
        String notice=simpleStart
            ? "永久免费，无需购买或激活。\n\n按网络 IP 自动匹配本地频道。"
              +"自动测速并共享线路检测结果，参与质量评估。"
            : text(a);
        TextView copy=new TextView(a);copy.setText(notice);copy.setTextSize(a.simple?17:15);
        copy.setTextColor(PlayerStyle.PEARL);copy.setPadding(0,dp(a,4),0,dp(a,6));copy.setLineSpacing(dp(a,1),1f);
        details.addView(copy,-1,-2);
        Switch geo=new Switch(a);
        if(!automatic&&!AppConfig.service(a).isEmpty()){
            geo.setText("按网络 IP 识别地区");
            geo.setChecked(online(a));geo.setTextSize(a.simple?17:15);geo.setFocusable(true);
            PlayerStyle.switchStyle(geo);
            details.addView(geo,-1,-2);
        }
        boolean offer=first && !automatic && !AppConfig.service(a).isEmpty();
        int size=a.simple?18:15;
        Button share=PlayerStyle.button(a,"同意并自动共享",!a.tv,false,size);
        Button yes=PlayerStyle.button(a,simpleStart?"同意并看电视":offer?"仅本机测速":"同意并开启本机测速",
                !offer&&!a.tv,false,size);
        Button basic=PlayerStyle.button(a,"同意，仅播放",false,false,size);
        LinearLayout actions=new Choices(a);
        actions.setPadding(0,dp(a,8),0,0);
        // A single explicit choice starts sharing. A local-only choice never submits reports.
        if(offer)actions.addView(share,-1,-2);
        actions.addView(yes,-1,-2);
        if(!simpleStart)actions.addView(basic,-1,-2);
        Button last=simpleStart?yes:basic;
        last.setNextFocusRightId(exit.getId());
        exit.setNextFocusLeftId(last.getId());
        body.addView(actions,-1,-2);
        AlertDialog dialog=new AlertDialog.Builder(a).setView(body).setCancelable(!first).create();
        dialog.setOwnerActivity(a);
        View.OnClickListener accept=v->{
            if(!a.foreground||a.isFinishing()||!dialog.isShowing())return;
            if(simpleStart){
                choose(a,true,true);
                ReportSync.setEnabled(a,true);
                if(Regional.auto(a))Node.prefs(a).edit().putBoolean(Regional.AUTO,true).apply();
                dialog.dismiss();
                a.startViewing();
                return;
            }
            boolean identify=automatic?online(a):geo.isChecked();
            boolean newGeo=identify&&!online(a);
            boolean revokeGeo=!identify&&Regional.auto(a);
            choose(a,v==yes||v==share,identify);
            if(offer && v==share)ReportSync.setEnabled(a,true);
            dialog.dismiss();
            if(first)a.startViewing();
            else {
                if(!testing(a))a.quiet.stop();
                else if(a.rendering&&!a.paused&&!a.buffering)a.quiet.stable();
                if(newGeo)a.detectArea();
                else if(revokeGeo){a.areas.cancel();a.switchCatalog(false);a.areas.reopen();}
                a.render();
            }
        };
        share.setOnClickListener(accept);yes.setOnClickListener(accept);basic.setOnClickListener(accept);
        exit.setOnClickListener(v->{dialog.dismiss();if(first)a.finish();});
        shown=new WeakReference<>(dialog);
        PlaybackWindow.show(dialog);
        if(a.tv){
            // Do not put initial remote focus on the exit button in the title row.
            Button primary=offer?share:yes;
            primary.setFocusableInTouchMode(true);
            primary.requestFocus();
        }
        if(dialog.getWindow()!=null)dialog.getWindow().setLayout(
            Math.min(dp(a,560),a.getResources().getDisplayMetrics().widthPixels),-2);
    }
}
