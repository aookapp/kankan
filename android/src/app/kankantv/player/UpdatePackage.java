package app.kankantv.player;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Network;
import android.os.Build;
import android.util.JsonReader;
import android.util.JsonToken;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Fetch and validate this app's update. Never installs, grants or opens anything. */
public final class UpdatePackage {
    private static final int MAX_JSON=32*1024;
    private static final long MAX_APK=128L*1024*1024;
    private static final Pattern PACKAGE=Pattern.compile("[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+");
    private static final Pattern LINK=Pattern.compile(
            "(?i)//|\\\\|(?:https?|ftp|file|intent|javascript|mailto|tel|data|market|sms):|www\\.|"
            +"(?:[a-z0-9_-]+\\.)+[a-z]{2,}(?![a-z])|(?:[0-9]{1,3}\\.){3}[0-9]{1,3}|"
            +"BEGIN [A-Z ]*KEY");
    private UpdatePackage(){}

    public static final class Info {
        public final String packageName,versionName,apk,sha256,notes;
        public final int versionCode,minSdk;
        public final long size;

        private Info(String name,int code,String version,int minimum,String filename,
                     long length,String digest,String notes){
            packageName=name;versionCode=code;versionName=version;minSdk=minimum;
            apk=filename;size=length;sha256=digest;this.notes=notes;
        }
    }

    private static void require(boolean valid)throws IOException{
        if(!valid)throw new IOException();
    }

    private static String string(JsonReader reader)throws IOException{
        require(reader.peek()==JsonToken.STRING);
        return reader.nextString();
    }

    private static int positive(JsonReader reader)throws IOException{
        require(reader.peek()==JsonToken.NUMBER);
        String token=reader.nextString();
        require(token.matches("[1-9][0-9]{0,9}"));
        return Integer.parseInt(token);
    }

    private static boolean validNotes(String notes){
        if(notes.length()>500 || !StandardCharsets.UTF_8.newEncoder().canEncode(notes) ||
                LINK.matcher(java.text.Normalizer.normalize(notes,java.text.Normalizer.Form.NFKC)).find())return false;
        for(int i=0;i<notes.length();i++){
            char ch=notes.charAt(i);
            if(ch=='\n')continue;
            if(Character.isISOControl(ch)||Character.getType(ch)==Character.FORMAT)return false;
        }
        return true;
    }

    public static Info parse(byte[] raw,String packageName)throws IOException{
        require(raw!=null && raw.length>0 && raw.length<=MAX_JSON &&
                packageName!=null && PACKAGE.matcher(packageName).matches());
        String json=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
        int schema=0,code=0,minimum=0,size=0;
        String name="",version="",filename="",digest="",notes="";
        Set<String> keys=new HashSet<>();
        try(JsonReader reader=new JsonReader(new StringReader(json))){
            reader.setLenient(false);
            reader.beginObject();
            while(reader.hasNext()){
                String key=reader.nextName();
                require(keys.add(key));
                switch(key){
                    case "schema":schema=positive(reader);break;
                    case "packageName":name=string(reader);break;
                    case "versionCode":code=positive(reader);break;
                    case "versionName":version=string(reader);break;
                    case "minSdk":minimum=positive(reader);break;
                    case "apk":filename=string(reader);break;
                    case "size":size=positive(reader);break;
                    case "sha256":digest=string(reader);break;
                    case "notes":notes=string(reader).replace("\r\n","\n");break;
                    default:throw new IOException();
                }
            }
            reader.endObject();
            require(reader.peek()==JsonToken.END_DOCUMENT);
            require(schema==1 && packageName.equals(name) && code>0 && minimum>0 &&
                    version.length()<=48 && version.matches("[0-9]+\\.[0-9]+\\.[0-9]+") && size>0 && size<=MAX_APK &&
                    filename.equals(name+"-"+code+".apk") && digest.matches("[a-f0-9]{64}") &&
                    validNotes(notes));
            return new Info(name,code,version,minimum,filename,size,digest,notes);
        }catch(IOException|RuntimeException invalid){throw new IOException("更新清单无效");}
    }

    static String endpoint(String base,String name,Info info)throws IOException{
        require(base!=null && !base.isEmpty() && name!=null && PACKAGE.matcher(name).matches());
        try{
            URI root=URI.create(base);
            require("https".equalsIgnoreCase(root.getScheme()) && Catalog.isPublicUrl(base)
                    && root.getRawUserInfo()==null && root.getRawQuery()==null && root.getRawFragment()==null
                    && (root.getRawPath().isEmpty()||root.getRawPath().equals("/")));
            if(info!=null)require(name.equals(info.packageName) && info.apk.equals(name+"-"+info.versionCode+".apk"));
            return "https://"+root.getRawAuthority()+"/updates/"+(info==null?name+".json":info.apk);
        }catch(IllegalArgumentException bad){throw new IOException();}
    }

    private static final class Missing extends FileNotFoundException {}

    private static void fetch(Context c,Network n,Info info,AtomicBoolean cancelled,OutputStream out)throws IOException{
        String url=endpoint(AppConfig.updateBase(c),c.getPackageName(),info);
        SubscriptionReader.Current current=()->!cancelled.get() && !Thread.currentThread().isInterrupted() &&
                n!=null && Terms.ready(c) && n.equals(Node.viewNetwork(c));
        require(current.valid());
        // One network-bound connection. No cookies, shared client state, proxy
        // credentials or automatic redirects to a second origin.
        OkHttpClient client=SubscriptionReader.publicClient(n,current)
                .newBuilder().connectTimeout(5,TimeUnit.SECONDS).readTimeout(10,TimeUnit.SECONDS)
                .callTimeout(info==null?12:180,TimeUnit.SECONDS).build();
        Request request=new Request.Builder().url(url).header("User-Agent",Lists.clientName(c))
                .header("Accept-Encoding","identity").header("Cache-Control","no-cache").build();
        try(Response response=client.newCall(request).execute()){
            transfer(response,info,out,cancelled,current);
        }
    }

    static void transfer(Response response,Info info,OutputStream out,AtomicBoolean cancelled,
                         SubscriptionReader.Current current)throws IOException{
        require(current.valid());
        if(info==null && response.code()==404)throw new Missing();
        ResponseBody body=response.body();
        require(response.code()==200 && body!=null && response.header("Content-Range")==null &&
                "identity".equalsIgnoreCase(response.header("Content-Encoding","identity")));
        long declared=body.contentLength(),limit=info==null?MAX_JSON:info.size;
        require(declared<0 || (info==null ? declared<=MAX_JSON : declared==info.size));
        long total=0,nextCheck=0;
        byte[] buffer=new byte[info==null?4096:65536];
        try(InputStream in=body.byteStream()){
            for(int count;(count=in.read(buffer))!=-1;){
                require(!cancelled.get() && !Thread.currentThread().isInterrupted() && count<=limit-total);
                if(total>=nextCheck){
                    require(current.valid());
                    nextCheck=total+256*1024;
                }
                out.write(buffer,0,count);
                total+=count;
            }
        }
        require(total>0 && (info==null || total==info.size) && (declared<0 || declared==total)
                && !cancelled.get() && current.valid());
    }

    public static Info check(Context c,Network n)throws IOException{
        try{
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            fetch(c,n,null,new AtomicBoolean(),out);
            Info info=parse(out.toByteArray(),c.getPackageName());
            require(n.equals(Node.viewNetwork(c)) && Terms.ready(c));
            return info;
        }catch(Missing absent){throw new FileNotFoundException();}
        catch(IOException|RuntimeException invalid){throw new IOException("无法读取更新清单");}
    }

    private static File directory(Context c)throws IOException{
        File cache=c.getCacheDir();
        require(cache!=null);
        File dir=new File(cache.getCanonicalFile(),"app-updates");
        require(dir.equals(dir.getCanonicalFile()));
        return dir;
    }

    public static File download(Context c,Network n,Info info,AtomicBoolean cancelled)throws IOException{
        File temp=null;
        boolean verified=false;
        try{
            require(cancelled!=null && !cancelled.get() && info!=null &&
                    c.getPackageName().equals(info.packageName) && Build.VERSION.SDK_INT>=info.minSdk);
            require(n!=null && n.equals(Node.viewNetwork(c)) && Terms.ready(c) && !AppConfig.updateBase(c).isEmpty());
            PackageInfo installed=c.getPackageManager().getPackageInfo(c.getPackageName(),0);
            require(info.versionCode>code(installed));
            File dir=directory(c);
            require(dir.isDirectory() || dir.mkdirs());
            temp=File.createTempFile("update-"+info.versionCode+"-",".apk",dir);
            try(FileOutputStream out=new FileOutputStream(temp)){
                fetch(c,n,info,cancelled,out);
                out.getFD().sync();
            }
            require(!cancelled.get() && n.equals(Node.viewNetwork(c)));
            verify(c,temp,info,cancelled);
            require(!cancelled.get() && !Thread.currentThread().isInterrupted() && Terms.ready(c)
                    && n.equals(Node.viewNetwork(c)));
            verified=true;
            return temp;
        }catch(IOException|PackageManager.NameNotFoundException|RuntimeException failure){
            throw new IOException("更新包下载或校验失败");
        }finally{
            if(!verified && temp!=null)temp.delete();
        }
    }

    public static void verify(Context c,File file,Info info)throws IOException{
        verify(c,file,info,new AtomicBoolean());
    }

    @SuppressWarnings("deprecation")
    private static void verify(Context c,File file,Info info,AtomicBoolean cancelled)throws IOException{
        try{
            require(info!=null && c.getPackageName().equals(info.packageName) && Build.VERSION.SDK_INT>=info.minSdk);
            require(file!=null && file.getName().endsWith(".apk"));
            File owned=new File(directory(c),file.getName());
            require(owned.equals(file.getAbsoluteFile()) && owned.equals(file.getCanonicalFile()));
            checkDigest(owned,info,cancelled);
            PackageManager pm=c.getPackageManager();
            int flags=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
            PackageInfo installed=pm.getPackageInfo(c.getPackageName(),flags);
            PackageInfo candidate=pm.getPackageArchiveInfo(owned.getPath(),flags);
            checkPackage(info,installed,candidate);
            require(!cancelled.get() && owned.length()==info.size);
        }catch(IOException|PackageManager.NameNotFoundException|RuntimeException failure){
            throw new IOException("更新包校验失败");
        }
    }

    static void checkDigest(File file,Info info,AtomicBoolean cancelled)throws IOException{
        require(file.isFile() && file.length()==info.size && info.size>0 && info.size<=MAX_APK);
        MessageDigest digest;
        try{digest=MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException impossible){throw new IOException();}
        try(InputStream in=new FileInputStream(file)){
            byte[] buffer=new byte[65536];
            long count=0;
            for(int n;(n=in.read(buffer))!=-1;){
                require(!cancelled.get() && !Thread.currentThread().isInterrupted() && n<=info.size-count);
                digest.update(buffer,0,n);
                count+=n;
            }
            require(count==info.size);
        }
        StringBuilder hex=new StringBuilder(64);
        for(byte v:digest.digest())hex.append(Character.forDigit((v>>>4)&15,16)).append(Character.forDigit(v&15,16));
        require(info.sha256.contentEquals(hex));
    }

    @SuppressWarnings("deprecation")
    private static long code(PackageInfo info){
        return Build.VERSION.SDK_INT>=28?Api28.code(info):info.versionCode;
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signers(PackageInfo info){
        return Build.VERSION.SDK_INT>=28?Api28.signers(info):info.signatures;
    }

    static void checkPackage(Info info,PackageInfo installed,PackageInfo candidate)throws IOException{
        require(installed!=null && candidate!=null && candidate.applicationInfo!=null &&
                info.packageName.equals(installed.packageName) && info.packageName.equals(candidate.packageName)
                && info.versionName.equals(candidate.versionName) && code(candidate)==info.versionCode
                && code(candidate)>code(installed) && Build.VERSION.SDK_INT>=info.minSdk);
        // On API 23 the archive parser rejects incompatible packages. The
        // public minimum SDK field is available for an exact check from API 24.
        if(Build.VERSION.SDK_INT>=24)require(Api24.minimum(candidate)==info.minSdk);
        require(certificates(signers(installed)).equals(certificates(signers(candidate))));
    }

    private static Set<Signature> certificates(Signature[] signers)throws IOException{
        require(signers!=null && signers.length>0);
        Set<Signature> unique=new HashSet<>();
        for(Signature signer:signers)require(signer!=null && signer.toByteArray().length>0 && unique.add(signer));
        return unique;
    }

    @android.annotation.TargetApi(24)
    private static final class Api24 {
        static int minimum(PackageInfo info){return info.applicationInfo.minSdkVersion;}
    }

    @android.annotation.TargetApi(28)
    private static final class Api28 {
        static long code(PackageInfo info){return info.getLongVersionCode();}
        static Signature[] signers(PackageInfo info){
            return info.signingInfo==null?null:info.signingInfo.getApkContentsSigners();
        }
    }
}
