package app.kankantv.player;

import android.content.Context;
import android.net.Network;
import android.os.Build;
import android.util.AtomicFile;
import android.util.JsonReader;
import android.util.JsonToken;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Optional publisher filters. Never edit a playlist or the viewer's hidden-channel list. */
public final class OfficialBlocklist {
    private static final String FILE="blocklist.json";
    private static final String ENABLED="officialBlocklist";
    private static final int MAX_BYTES=65536, MAX_RULES=512;
    private static final long MAX_INTEGER=9007199254740991L;
    private static final Pattern HASH=Pattern.compile("[a-f0-9]{64}");
    private static final Pattern IPV4=Pattern.compile("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}");
    private static final Rules EMPTY=new Rules();
    private static File loadedFile;
    private static Rules loaded;
    private static volatile long version;
    static long version(){return version;}
    private OfficialBlocklist(){}

    public static boolean available(Context c){return AppConfig.officialBlocklist(c);}
    public static boolean enabled(Context c){
        return available(c)&&Node.prefs(c).getBoolean(ENABLED,false);
    }
    public static int count(Context c){return available(c)?current(c).size():0;}
    public static synchronized boolean setEnabled(Context c,boolean value){
        if(!available(c))return false;
        if(enabled(c)==value)return true;
        Node.prefs(c).edit().putBoolean(ENABLED,value).apply();
        version++;
        return true;
    }

    static final class Rules {
        private long revision;
        private final Set<String> hosts=new HashSet<>(), suffixes=new HashSet<>(),
                prefixes=new HashSet<>(), streams=new HashSet<>();
        int size(){return hosts.size()+suffixes.size()+prefixes.size()+streams.size();}
        long revision(){return revision;}

        private boolean blockedHost(String host){
            if(!hosts.isEmpty()&&hosts.contains(hash(host)))return true;
            if(host.indexOf(':')>=0)return false;
            if(IPV4.matcher(host).matches()){
                if(prefixes.isEmpty())return false;
                int two=host.indexOf('.',host.indexOf('.')+1)+1;
                return prefixes.contains(hash(host.substring(0,two))) ||
                        prefixes.contains(hash(host.substring(0,host.lastIndexOf('.')+1)));
            }
            if(suffixes.isEmpty())return false;
            for(int i=0;i<host.length();){
                if(suffixes.contains(hash(host.substring(i))))return true;
                int dot=host.indexOf('.',i);
                if(dot<0)break;
                i=dot+1;
            }
            return false;
        }

        private boolean blocked(Catalog.Entry entry,Map<String,Boolean> seen){
            // SourceClass is a UI hint. A pinned personal import is still personal.
            if(entry.operator==null && !"cn".equals(entry.feed) && !"hn".equals(entry.feed))return false;
            if(streams.contains(entry.id))return true;
            if(hosts.isEmpty()&&prefixes.isEmpty()&&suffixes.isEmpty())return false;
            String host=URI.create(entry.url).getHost();
            if(host==null)return false;
            host=host.toLowerCase(Locale.ROOT);
            if(host.startsWith("[")&&host.endsWith("]"))host=host.substring(1,host.length()-1);
            Boolean hit=seen.get(host);
            if(hit==null){hit=blockedHost(host);seen.put(host,hit);}
            return hit;
        }

        List<Catalog.Entry> filter(List<Catalog.Entry> entries){
            if(size()==0||entries.isEmpty())return entries;
            List<Catalog.Entry> kept=new ArrayList<>(entries.size());
            Map<String,Boolean> seen=new HashMap<>();
            for(Catalog.Entry entry:entries)if(!blocked(entry,seen))kept.add(entry);
            return kept;
        }
    }

    static String hash(String text){
        try{
            byte[] bytes=MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder(64);
            for(byte value:bytes)result.append(Character.forDigit((value>>>4)&15,16))
                    .append(Character.forDigit(value&15,16));
            return result.toString();
        }catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }

    static Rules parse(byte[] bytes)throws IOException{
        if(bytes==null||bytes.length==0||bytes.length>MAX_BYTES)throw new IOException();
        String raw=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        Rules result=new Rules();
        Set<String> fields=new HashSet<>();
        try(JsonReader reader=new JsonReader(new StringReader(raw))){
            reader.setLenient(false);
            reader.beginObject();
            while(reader.hasNext()){
                String name=reader.nextName();
                if(!fields.add(name))throw new IOException();
                if(name.equals("revision")||name.equals("schema")){
                    if(reader.peek()!=JsonToken.NUMBER)throw new IOException();
                    String token=reader.nextString();
                    if(!token.matches("[1-9][0-9]{0,15}"))throw new IOException();
                    long n=Long.parseLong(token);
                    if(n>MAX_INTEGER)throw new IOException();
                    if(name.equals("revision"))result.revision=n;
                    else if(n!=1)throw new IOException();
                    continue;
                }
                Set<String> bucket;
                switch(name){
                    case "hosts":bucket=result.hosts;break;
                    case "suffixes":bucket=result.suffixes;break;
                    case "prefixes":bucket=result.prefixes;break;
                    case "streams":bucket=result.streams;break;
                    default:throw new IOException();
                }
                reader.beginArray();
                while(reader.hasNext()){
                    if(reader.peek()!=JsonToken.STRING || result.size()>=MAX_RULES)throw new IOException();
                    String value=reader.nextString();
                    if(!HASH.matcher(value).matches()||!bucket.add(value))throw new IOException();
                }
                reader.endArray();
            }
            reader.endObject();
            if(fields.size()!=6 || reader.peek()!=JsonToken.END_DOCUMENT)throw new IOException();
            return result;
        }catch(RuntimeException invalid){throw new IOException("Invalid blocklist");}
    }

    static byte[] read(InputStream in)throws IOException{
        try(InputStream input=in;ByteArrayOutputStream data=new ByteArrayOutputStream()){
            byte[] buffer=new byte[4096];
            for(int n;(n=input.read(buffer))!=-1;){
                if(Thread.currentThread().isInterrupted()||data.size()+n>MAX_BYTES)throw new IOException();
                data.write(buffer,0,n);
            }
            return data.toByteArray();
        }
    }

    private static File file(Context c){
        return new File(c.getFilesDir(),"blocklist-"+AppConfig.consentScope(c)+".json");
    }
    private static String revisionKey(Context c){return ENABLED+".revision."+AppConfig.consentScope(c);}

    private static synchronized Rules current(Context c){
        File file=file(c);
        if(file.equals(loadedFile))return loaded;
        Rules best=EMPTY;
        try{best=parse(read(c.getAssets().open(FILE)));}catch(IOException ignored){}
        try{
            Rules cached=parse(read(new AtomicFile(file).openRead()));
            if(cached.revision>best.revision && cached.revision>=Node.prefs(c).getLong(revisionKey(c),0))
                best=cached;
        }catch(IOException ignored){}
        loadedFile=file;
        loaded=best;
        return best;
    }

    static Rules active(Context c){return enabled(c)?current(c):EMPTY;}

    static synchronized boolean install(Context c,byte[] data)throws IOException{
        if(!enabled(c))return false;
        Rules next=parse(data);
        if(next.revision<=current(c).revision || next.revision<Node.prefs(c).getLong(revisionKey(c),0))
            return false;
        if(Build.VERSION.SDK_INT>=26)Lists.replace(c,loadedFile,data);
        else{
            AtomicFile atomic=new AtomicFile(loadedFile);
            FileOutputStream out=atomic.startWrite();
            try{out.write(data);atomic.finishWrite(out);}
            catch(IOException error){atomic.failWrite(out);throw error;}
        }
        loaded=next;
        version++;
        Node.prefs(c).edit().putLong(revisionKey(c),next.revision).apply();
        return true;
    }

    static boolean refresh(Context c,Network n,Regional.Current current){
        return n!=null && refresh(c,()->n.equals(Node.viewNetwork(c))&&current.valid(),
                url->Lists.getOn(c,n,url));
    }
    static boolean refresh(Context c,Regional.Current current,Lists.Fetch fetch){
        if(!enabled(c)||!Terms.ready(c)||!AppConfig.subscriptions(c)||!current.valid())return false;
        try{
            byte[] data=fetch.read(AppConfig.asset(c,FILE));
            return current.valid() && Terms.ready(c) && install(c,data);
        }catch(IOException|RuntimeException ignored){return false;}
    }
}
