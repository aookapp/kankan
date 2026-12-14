package com.dayucg.kankan;

import android.content.Context;
import android.net.Network;
import java.io.*;
import java.net.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

/** Optional, user-initiated imports. The original Kankan files remain independent. */
final class PublicFeeds {
    static final String[] PLAYLIST={
        "https://raw.githubusercontent.com/mytv-android/iptv-api/refs/heads/master/output/result.m3u",
        "https://gitee.com/mytv-android/iptv-api/raw/master/output/result.m3u"
    };
    static final String[] WEB={
        "https://raw.githubusercontent.com/mytv-android/iptv-api/refs/heads/master/output/webview.m3u",
        "https://gitee.com/mytv-android/iptv-api/raw/master/output/webview.m3u"
    };
    static final String[] LOCAL={
        "https://raw.githubusercontent.com/mytv-android/China-TV-Live-M3U8/main/iptv.m3u"
    };

    static byte[] get(Context c,String httpsUrl,int maxBytes) throws IOException {
        Network net=Node.wifi(c);
        if(net==null)throw new IOException("No Wi-Fi or Ethernet");
        URL target=new URL(httpsUrl);
        for(int attempt=0;attempt<5;attempt++){
            String host=target.getHost().toLowerCase(Locale.ROOT);
            if(!"https".equals(target.getProtocol())||target.getUserInfo()!=null||
                !(host.equals("github.com")||host.equals("raw.githubusercontent.com")||
                  host.equals("raw.giteeusercontent.com")||host.equals("api.github.com")||host.equals("gitee.com")||
                  host.endsWith(".gitee.com")||host.endsWith(".githubusercontent.com")))
                throw new IOException("Unexpected feed location");
            if(!net.equals(Node.wifi(c))||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            HttpURLConnection h=(HttpURLConnection)net.openConnection(target);
            try{
                h.setConnectTimeout(7000);h.setReadTimeout(12000);
                h.setUseCaches(false);h.setInstanceFollowRedirects(false);
                h.setRequestProperty("Accept-Encoding","identity");
                int code=h.getResponseCode();
                if((code==301||code==302||code==303||code==307||code==308)&&h.getHeaderField("Location")!=null){
                    target=new URL(target,h.getHeaderField("Location"));continue;
                }
                if(code!=200||h.getContentLengthLong()>maxBytes)throw new IOException("HTTP "+code);
                try(InputStream stream=h.getInputStream(); ByteArrayOutputStream output=new ByteArrayOutputStream()){
                    byte[] block=new byte[16384];
                    for(int n;(n=stream.read(block))!=-1;){
                        if(Thread.currentThread().isInterrupted()||output.size()+n>maxBytes)throw new IOException();
                        output.write(block,0,n);
                    }
                    if(!net.equals(Node.wifi(c)))throw new IOException("Network changed");
                    return output.toByteArray();
                }
            }finally{h.disconnect();}
        }
        throw new IOException("Redirect limit");
    }

    static List<Catalog.Entry> fetch(Context c,String[] urls,boolean web) throws IOException {
        for(String url:urls){
            try {
                String text=new String(get(c,url,4*1024*1024),StandardCharsets.UTF_8);
                List<Catalog.Entry> rows=parse(text,web);
                if(!rows.isEmpty())return rows;
            }catch(IOException ignored){}
        }
        throw new IOException("No compatible entries");
    }

    static List<Catalog.Entry> parse(String text,boolean web){
        text=text.replace("\uFEFF","").trim();
        if(!text.startsWith("#EXTM3U"))return Collections.emptyList();
        if(web) {
            StringBuilder out=new StringBuilder("#EXTM3U\n");
            String info=null;
            for(String row:text.split("\n")){
                String v=row.trim();
                if(v.startsWith("#EXTINF:"))info=v;
                else if(!v.isEmpty()&&!v.startsWith("#")){
                    if(info!=null && v.startsWith("webview://https://")){
                        String dest=v.substring("webview://".length());
                        if(Catalog.isPublicUrl(dest))out.append(info).append('\n').append(dest).append('\n');
                    }
                    info=null;
                }
            }
            text=out.toString();
        }
        return Catalog.parse(text);
    }

    static byte[] subset(List<Catalog.Entry> rows,Set<String> groups) throws IOException{
        StringBuilder out=new StringBuilder("#EXTM3U\n");
        for(Catalog.Entry e:rows)if(groups.contains(e.group))out.append(e.info).append('\n').append(e.url).append('\n');
        byte[] bytes=out.toString().getBytes(StandardCharsets.UTF_8);
        if(bytes.length>1024*1024)throw new IOException();
        Node.parse(bytes);
        return bytes;
    }
}
