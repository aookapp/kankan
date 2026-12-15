package app.kankantv.player;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.net.Network;
import android.os.Build;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import java.io.IOException;
import java.util.List;

/** Explicit local inputs. Network operations don't own or restart the current player. */
final class PersonalChannels {
    private final LiveActivity a;
    private volatile int epoch;
    private AlertDialog dialog;
    boolean busy;
    private final Runnable merge=()->applySaved(false);

    PersonalChannels(LiveActivity owner){a=owner;}

    private int dp(int size){return Math.round(size*a.getResources().getDisplayMetrics().density);}

    private EditText field(String label,String value,boolean address){
        EditText edit=new EditText(a);
        edit.setHint(label);edit.setContentDescription(label);edit.setSingleLine();
        PlayerStyle.field(edit);
        edit.setMinHeight(dp(a.simple?60:52));edit.setTextSize(a.simple?18:16);edit.setSaveEnabled(false);
        edit.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|
            (address?InputType.TYPE_TEXT_VARIATION_URI:InputType.TYPE_TEXT_VARIATION_NORMAL));
        if(Build.VERSION.SDK_INT>=26)edit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(address?8192:256)});
        edit.setText(value);
        if(address)edit.setSelection(0);
        return edit;
    }

    void stop(){
        epoch++;busy=false;
        a.main.removeCallbacks(merge);
        if(dialog!=null){AlertDialog old=dialog;dialog=null;old.dismiss();}
    }

    void edit(PersonalFeeds.Item item,boolean subscription){
        form(item,subscription,item==null?"":item.name,item==null?"":item.url,false);
    }

    void fromPhone(String name,String url,boolean subscription){
        if(!a.canView())return;
        a.dismissPanel();
        form(null,subscription,name,url,true);
    }

    private void form(PersonalFeeds.Item old,boolean subscription,String title,String address,boolean fromPhone){
        if(!a.canView()||dialog!=null)return;
        int ticket=++epoch;busy=false;
        ScrollView scroll=new ScrollView(a);
        LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20),dp(4),dp(20),dp(8));scroll.addView(body,-1,-2);
        EditText url=field(subscription?"M3U 订阅地址":"直播地址（HTTP 或 HTTPS）",address,true);
        EditText name=field("名称（可选）",title,false);
        TextView info=new TextView(a);
        String note=(fromPhone?"请核对手机发送的地址。":"")+
            (subscription?"打开应用时自动更新，失败时保留上次列表。":"支持单条直播链接，包括 M3U8。")+
            "请使用有权观看的公开地址。私人链接不参与共享。";
        info.setText(note);info.setTextColor(PlayerStyle.MUTED);info.setTextSize(a.simple?17:14);
        info.setPadding(0,dp(10),0,dp(6));
        body.addView(url,-1,-2);
        LinearLayout.LayoutParams nameRow=new LinearLayout.LayoutParams(-1,-2);
        nameRow.topMargin=dp(10);
        body.addView(name,nameRow);body.addView(info,-1,-2);
        String header=(old!=null?"编辑":"添加")+(subscription?"订阅":"直播链接");
        String positive=old!=null?"保存":subscription?"保存订阅":"保存并播放";
        AlertDialog editor=new AlertDialog.Builder(a).setTitle(header).setView(scroll)
            .setNegativeButton("取消",null).setPositiveButton(positive,null).create();
        dialog=editor;
        editor.setOnDismissListener(d->{
            if(dialog!=editor)return;
            dialog=null;
            if(ticket==epoch){epoch++;busy=false;}
            showEmptyPicker();
        });
        PlaybackWindow.show(editor);
        if(editor.getWindow()!=null)editor.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        Button save=editor.getButton(DialogInterface.BUTTON_POSITIVE);
        save.setOnClickListener(v->{
            if(busy||!a.canView()||dialog!=editor)return;
            String text=url.getText().toString().trim(),label=name.getText().toString().trim();
            if(!Catalog.isPublicUrl(text)){url.setError("请填写公开的 HTTP 或 HTTPS 地址");url.requestFocus();return;}
            boolean fetch=subscription&&(old==null||!text.equals(old.url));
            Network network=fetch?Node.viewNetwork(a):null;
            if(fetch&&network==null){info.setText("请先连接 Wi-Fi 或有线网络");return;}
            busy=true;save.setEnabled(false);url.setEnabled(false);name.setEnabled(false);
            info.setText(fetch?"正在读取订阅…":"正在保存…");
            class Commit {
                boolean active(){return ticket==epoch&&a.canView()&&dialog==editor&&editor.isShowing();}
                void message(Exception e){
                    if(!active())return;
                    busy=false;
                    editor.setCancelable(true);
                    editor.getButton(DialogInterface.BUTTON_NEGATIVE).setEnabled(true);
                    save.setEnabled(true);url.setEnabled(true);name.setEnabled(true);
                    String error=e instanceof PersonalFeeds.Error||e instanceof SubscriptionReader.Error?
                        e.getMessage():(fetch?"订阅读取失败，请检查网络和 M3U 地址":"未能保存，请检查地址与可用空间");
                    info.setTextColor(0xffffb7b7);info.setText(error);
                }
                void store(byte[] bytes){
                    if(!active())return;
                    // Until the download completes the user can still cancel. Once a local
                    // commit has begun, never present a cancel action that cannot be honoured.
                    editor.setCancelable(false);
                    editor.getButton(DialogInterface.BUTTON_NEGATIVE).setEnabled(false);
                    info.setText("正在保存…");
                    a.regionTask(()->{
                        try{
                            if(ticket!=epoch)return;
                            if(fetch&&!network.equals(Node.viewNetwork(a)))throw new IOException();
                            PersonalFeeds.Item item=PersonalFeeds.save(a,old==null?null:old.id,label,text,subscription,bytes);
                            a.main.post(()->{
                                if(!active()){if(a.canView())applySaved(false);return;}
                                busy=false;dialog=null;editor.dismiss();
                                if(old==null&&!subscription){
                                    a.catalog.reset();
                                    a.all=a.visibleCatalogue();
                                    a.refreshChannels();
                                    play(item);
                                }else{
                                    applySaved(false);
                                    a.toast(subscription?"已保存订阅 · "+item.count+" 条线路":"已保存，换台后使用新链接");
                                }
                            });
                        }catch(IOException|RuntimeException e){a.main.post(()->message(e));}
                    });
                }
            }
            Commit commit=new Commit();
            if(!fetch)commit.store(null);
            else a.regionTask(()->{
                try{
                    if(ticket!=epoch)return;
                    byte[] bytes=a.readSubscription(network,text);
                    a.main.post(()->commit.store(bytes));
                }catch(IOException|RuntimeException e){a.main.post(()->commit.message(e));}
            });
        });
    }

    void recover(){
        if(dialog!=null||!a.canView()||!PersonalFeeds.damaged(a))return;
        AlertDialog confirm=new AlertDialog.Builder(a).setTitle("修复个人列表？")
            .setMessage("本机保存的个人列表已损坏。将保留一份原文件备份并新建空列表，其他频道和收藏保留。")
            .setNegativeButton("取消",null)
            .setPositiveButton("保留备份并重建",(d,w)->{
                if(!a.canView())return;
                try{
                    if(PersonalFeeds.recover(a))a.toast("已保留原文件，可重新添加频道");
                    applySaved(false);
                }catch(IOException e){a.toast("无法备份，原文件已保留");}
            }).create();
        dialog=confirm;
        confirm.setOnDismissListener(d->{if(dialog==confirm)dialog=null;showEmptyPicker();});
        PlaybackWindow.show(confirm);
    }

    private void showEmptyPicker(){
        if(a.canView()&&a.shown.isEmpty()&&a.chooser==null&&dialog==null)a.showChannels();
    }

    void play(PersonalFeeds.Item item){
        if(!a.canView())return;
        String target=PersonalFeeds.firstId(a,item.id);
        a.catalog.flush();
        for(ChannelGuide.Channel channel:a.all){
            if(!channel.personal)continue;
            for(Catalog.Entry entry:channel.sources){
                if(entry.id.equals(target)){
                    if(a.channel!=null&&a.channel.id.equals(channel.id)&&a.session!=null&&
                            !a.paused&&a.channel.sources.get(a.line).id.equals(target))return;
                    a.selectPersonal(channel,target);
                    return;
                }
            }
        }
        a.toast("请在设置中检查已屏蔽频道，或重新选择线路");
    }

    private void applySaved(boolean removed){
        if(!a.canView())return;
        List<ChannelGuide.Channel> next=ChannelGuide.load(a);
        if(removed&&a.channel!=null&&a.channel.personal){
            a.catalog.apply(next,false,true);
        }else a.acceptCatalog(next);
        a.render();
    }

    void remove(PersonalFeeds.Item item){
        if(!a.canView()||dialog!=null)return;
        AlertDialog remove=new AlertDialog.Builder(a).setTitle("移除"+(item.subscription?"订阅":"直播链接")+"？")
            .setMessage("将从本机移除「"+item.name+"」。其他列表不受影响。")
            .setNegativeButton("取消",null)
            .setPositiveButton("移除",(d,w)->{
                if(!a.canView())return;
                try{
                    epoch++;busy=false;
                    PersonalFeeds.remove(a,item.id);
                    a.dismissPanel();applySaved(true);
                    if(a.chooser==null)a.openPanel(LiveActivity.PERSONAL);
                }catch(IOException|RuntimeException e){a.toast("无法移除，请稍后重试");}
            }).create();
        dialog=remove;
        remove.setOnDismissListener(d->{if(dialog==remove)dialog=null;showEmptyPicker();});
        PlaybackWindow.show(remove);
    }

    void primary(String id){
        if(!a.canView() || dialog!=null)return;
        if(!PersonalLineup.select(a,id)){a.toast("列表已变动，请重新选择");return;}
        // Leave the current programme and the open menu alone until the viewer tunes.
        applySaved(false);
        a.toast("已设为主列表，原台号保留");
    }

    void refreshSaved(){refresh(null);}

    void refresh(PersonalFeeds.Item requested){
        if(!a.canView()||dialog!=null)return;
        boolean manual=requested!=null;
        List<PersonalFeeds.Item> items=manual?java.util.Collections.singletonList(requested):
            PersonalLineup.ordered(a,PersonalFeeds.items(a));
        boolean any=false;
        for(PersonalFeeds.Item item:items)if(item.subscription){any=true;break;}
        if(!any)return;
        Network n=Node.viewNetwork(a);
        if(n==null){if(manual)a.toast("请先连接 Wi-Fi 或有线网络");return;}
        final int ticket=++epoch;
        busy=true;
        a.render();
        a.regionTask(()->{
            boolean changed=false;
            for(PersonalFeeds.Item item:items){
                if(!item.subscription)continue;
                if(ticket!=epoch)return;
                if(!n.equals(Node.viewNetwork(a)))break;
                try{
                    byte[] bytes=a.readSubscription(n,item.url);
                    if(ticket!=epoch)return;
                    if(!n.equals(Node.viewNetwork(a)))break;
                    if(PersonalFeeds.refresh(a,item,bytes)){
                        changed=true;
                        // Publish each committed snapshot even if a later network request is cancelled.
                        a.main.removeCallbacks(merge);
                        a.main.post(merge);
                    }
                }catch(IOException|RuntimeException ignored){/* Leave the last good item intact. */}
            }
            boolean success=changed;
            a.main.post(()->{
                if(ticket!=epoch||!a.canView())return;
                busy=false;
                a.render();
                if(manual)a.toast(success?"订阅已更新":"更新失败，已保留原列表");
            });
        });
    }
}
