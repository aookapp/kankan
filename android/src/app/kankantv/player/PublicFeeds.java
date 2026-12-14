package app.kankantv.player;

import android.content.Context;
import android.net.Network;
import java.io.*;
import java.net.*;
import java.util.*;
/** Only used for the optional station artwork. */
final class PublicFeeds {
    private PublicFeeds() {}
    static byte[] get(Context c,String httpsUrl,int maxBytes) throws IOException {
        Network net=Node.viewNetwork(c);
        if(net==null)throw new IOException("No Wi-Fi or Ethernet");
        URL target=new URL(httpsUrl);
        for(int attempt=0;attempt<5;attempt++){
            String host=target.getHost().toLowerCase(Locale.ROOT);
            if(!"https".equals(target.getProtocol())||target.getUserInfo()!=null||
                !(host.equals("github.com")||host.equals("raw.githubusercontent.com")||
                  host.equals("raw.giteeusercontent.com")||host.equals("api.github.com")||host.equals("gitee.com")||
                  host.endsWith(".gitee.com")||host.endsWith(".githubusercontent.com")))
                throw new IOException("Unexpected feed location");
            if(!net.equals(Node.viewNetwork(c))||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            HttpURLConnection h=(HttpURLConnection)net.openConnection(target);
            try{
                h.setConnectTimeout(7000);h.setReadTimeout(12000);
                h.setUseCaches(false);h.setInstanceFollowRedirects(false);
                h.setRequestProperty("Accept-Encoding","identity");
                int code=h.getResponseCode();
                if((code==301||code==302||code==303||code==307||code==308)&&h.getHeaderField("Location")!=null){
                    target=new URL(target,h.getHeaderField("Location"));continue;
                }
                if(code!=200||h.getContentLength()>maxBytes)throw new IOException("HTTP "+code);
                try(InputStream stream=h.getInputStream(); ByteArrayOutputStream output=new ByteArrayOutputStream()){
                    byte[] block=new byte[16384];
                    for(int n;(n=stream.read(block))!=-1;){
                        if(Thread.currentThread().isInterrupted()||output.size()+n>maxBytes)throw new IOException();
                        output.write(block,0,n);
                    }
                    if(!net.equals(Node.viewNetwork(c)))throw new IOException("Network changed");
                    return output.toByteArray();
                }
            }finally{h.disconnect();}
        }
        throw new IOException("Redirect limit");
    }
}
