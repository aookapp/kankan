package app.kankantv.player;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** All responses and signing identities are in-memory fixtures. Never invokes an installer. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35})
@SuppressWarnings("deprecation")
public class UpdatePackageTest {
    private static final String APP="app.kankantv.player";
    private static final String BASE="https://updates.example.org";
    private static final String HASH="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private static final byte[] CONTENT="abc".getBytes(StandardCharsets.UTF_8);

    private static JSONObject manifest()throws Exception{
        return new JSONObject().put("schema",1).put("packageName",APP).put("versionCode",17)
                .put("versionName","1.9.3").put("minSdk",23).put("apk",APP+"-17.apk")
                .put("size",3L).put("sha256",HASH).put("notes","优化选台\n改善播放");
    }
    private static UpdatePackage.Info parse(JSONObject data)throws IOException{
        return UpdatePackage.parse(data.toString().getBytes(StandardCharsets.UTF_8),APP);
    }

    @Test public void packageSpecificVersionedFileAndOptionalNotes()throws Exception{
        UpdatePackage.Info info=parse(manifest());
        assertEquals(APP,info.packageName);
        assertEquals(17,info.versionCode);
        assertEquals("1.9.3",info.versionName);
        assertEquals(23,info.minSdk);
        assertEquals(3L,info.size);
        assertEquals(HASH,info.sha256);
        assertEquals("优化选台\n改善播放",info.notes);
        JSONObject noNotes=manifest();
        noNotes.remove("notes");
        assertEquals("",parse(noNotes).notes);
        assertEquals("",parse(manifest().put("notes","")).notes);
        assertEquals("一\n二",parse(manifest().put("notes","一\r\n二")).notes);
        assertEquals(128L*1024*1024,parse(manifest().put("size",128L*1024*1024)).size);
        assertEquals(BASE+"/updates/"+APP+".json",UpdatePackage.endpoint(BASE,APP,null));
        assertEquals(BASE+"/updates/"+APP+"-17.apk",UpdatePackage.endpoint(BASE+"/",APP,info));
        assertThrows(IOException.class,()->UpdatePackage.endpoint(BASE,APP+".other",info));
        for(String invalid:new String[]{"","http://example.org","https://127.0.0.1","https://local.lan",
                "https://user@example.org","https://example.org/subdir","https://example.org?query",
                "https://example.org/#section","https://example.org:99999"}){
            assertThrows(IOException.class,()->UpdatePackage.endpoint(invalid,APP,info));
        }
    }

    @Test public void malformedProfilesAndUnsafeNotesAreRejected()throws Exception{
        Object[][] invalid={
            {"schema",2},{"packageName",APP+".other"},{"size",0},{"size",134217729L},{"size","3"},
            {"versionCode",0},{"versionCode",2147483648L},{"versionCode","17"},{"versionName","1.9"},
            {"versionName","v1.9.3"},{"versionName","1.9.3-beta"},{"minSdk",-1},{"minSdk",true},
            {"apk","../"+APP+"-17.apk"},{"apk",APP+"-16.apk"},{"apk",APP+"-17.apk?token=secret"},
            {"apk",BASE+"/updates/"+APP+"-17.apk"},{"sha256",HASH.substring(1)},{"sha256",HASH.toUpperCase(java.util.Locale.ROOT)},
            {"notes",JSONObject.NULL},{"notes","abc\tdef"},{"notes","访问 https://example.org"},
            {"notes","www.example.org"},{"notes","请查看 example.org"},{"notes","abc\u202edef"},
            {"notes","file:///tmp/app"},{"notes","C:\\archive"},{"notes","BEGIN PRIVATE KEY"},{"extra","unexpected"}
        };
        for(Object[] pair:invalid){
            JSONObject bad=manifest().put((String)pair[0],pair[1]);
            assertThrows((String)pair[0],IOException.class,()->parse(bad));
        }
        char[] note=new char[500];Arrays.fill(note,'字');
        assertEquals(500,parse(manifest().put("notes",new String(note))).notes.length());
        assertThrows(IOException.class,()->parse(manifest().put("notes",new String(note)+"字")));
        String original=manifest().toString();
        for(String text:new String[]{original+"{}",original.replace("\"schema\":1","\"schema\":1,\"schema\":1"),
                original.replace("\"size\":3","\"size\":3.0"),original.replace("\"size\":3","\"size\":3e0")}){
            assertThrows(IOException.class,()->UpdatePackage.parse(text.getBytes(StandardCharsets.UTF_8),APP));
        }
        assertThrows(IOException.class,()->UpdatePackage.parse(new byte[32769],APP));
        assertThrows(IOException.class,()->UpdatePackage.parse(new byte[]{(byte)0x80},APP));
    }

    // Synthetic response with an independent declared length, never sent to any server.
    private static Response response(int status,long length,byte[] body){
        return new Response.Builder().protocol(Protocol.HTTP_1_1)
                .request(new Request.Builder().url(BASE+"/fixture").build())
                .header("Location","https://other.example.org/file")
                .code(status).message("fixture").body(ResponseBody.create(new Buffer().write(body),null,length)).build();
    }
    private static byte[] transfer(Response response,UpdatePackage.Info info,AtomicBoolean cancel,
                                   SubscriptionReader.Current current)throws IOException{
        try(Response closable=response){
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            UpdatePackage.transfer(closable,info,out,cancel,current);
            return out.toByteArray();
        }
    }

    @Test public void onlyAnActualMissingManifestSignalsNoPublication()throws Exception{
        AtomicBoolean live=new AtomicBoolean();
        FileNotFoundException absent=assertThrows(FileNotFoundException.class,
                ()->transfer(response(404,3,CONTENT),null,live,()->true));
        assertNull(absent.getMessage());
        UpdatePackage.Info info=parse(manifest());
        for(int status:new int[]{204,206,301,302,303,307,308,401,403,404,500}){
            IOException failure=assertThrows(IOException.class,
                    ()->transfer(response(status,3,CONTENT),info,live,()->true));
            assertFalse(failure instanceof FileNotFoundException);
        }
        assertThrows(IOException.class,()->transfer(response(200,-1,new byte[32769]),null,live,()->true));
        assertEquals(32768,transfer(response(200,-1,new byte[32768]),null,live,()->true).length);
    }

    @Test public void rejectsBrokenPartialOrCancelledTransfersAndNetworkChanges()throws Exception{
        UpdatePackage.Info info=parse(manifest());
        AtomicBoolean cancel=new AtomicBoolean();
        assertArrayEquals(CONTENT,transfer(response(200,3,CONTENT),info,cancel,()->true));
        assertArrayEquals(CONTENT,transfer(response(200,-1,CONTENT),info,cancel,()->true));
        assertThrows(IOException.class,()->transfer(response(200,4,CONTENT),info,cancel,()->true));
        assertThrows(IOException.class,()->transfer(response(200,-1,new byte[2]),info,cancel,()->true));
        assertThrows(IOException.class,()->transfer(response(200,-1,new byte[4]),info,cancel,()->true));
        assertThrows(IOException.class,()->transfer(response(200,3,CONTENT).newBuilder()
                .header("Content-Range","bytes 0-2/22").build(),info,cancel,()->true));
        int[] checks={0};
        assertThrows(IOException.class,()->transfer(response(200,3,CONTENT),info,cancel,()->++checks[0]<3));
        cancel.set(true);
        assertThrows(IOException.class,()->transfer(response(200,3,CONTENT),info,cancel,()->true));
    }

    @Test public void changingBytesWithoutChangingLengthCannotPassVerification()throws Exception{
        UpdatePackage.Info info=parse(manifest());
        Context c=RuntimeEnvironment.getApplication();
        File file=File.createTempFile("fixture-",".apk",c.getCacheDir());
        try{
            Files.write(file.toPath(),CONTENT);
            UpdatePackage.checkDigest(file,info,new AtomicBoolean());
            assertThrows(IOException.class,()->UpdatePackage.verify(c,file,info));
            assertTrue(file.isFile());
            Files.write(file.toPath(),new byte[]{1,2,3});
            assertThrows(IOException.class,()->UpdatePackage.checkDigest(file,info,new AtomicBoolean()));
            Files.write(file.toPath(),new byte[]{1,2});
            assertThrows(IOException.class,()->UpdatePackage.checkDigest(file,info,new AtomicBoolean()));
        }finally{file.delete();}
    }

    private static PackageInfo signed(int code,Signature... signers){
        PackageInfo info=new PackageInfo();
        info.packageName=APP;
        info.versionName="1.9.3";
        info.versionCode=code;
        info.applicationInfo=new ApplicationInfo();
        if(Build.VERSION.SDK_INT>=24)info.applicationInfo.minSdkVersion=23;
        if(Build.VERSION.SDK_INT>=28){
            info.signingInfo=new SigningInfo();
            shadowOf(info.signingInfo).setSignatures(signers);
        }else info.signatures=signers;
        return info;
    }

    @Test public void packageVersionAndEntireCurrentSignerSetMustMatch()throws Exception{
        UpdatePackage.Info release=parse(manifest());
        Signature a=new Signature(new byte[]{1}),b=new Signature(new byte[]{2});
        PackageInfo old=signed(16,a);
        UpdatePackage.checkPackage(release,old,signed(17,a));
        UpdatePackage.checkPackage(release,signed(16,a,b),signed(17,b,a));
        for(PackageInfo bad:new PackageInfo[]{null,signed(17),signed(17,b),signed(17,a,b),
                signed(17,a,a),signed(16,a),signed(18,a)}){
            assertThrows(IOException.class,()->UpdatePackage.checkPackage(release,old,bad));
        }
        PackageInfo changed=signed(17,a);
        changed.packageName=APP+".other";
        assertThrows(IOException.class,()->UpdatePackage.checkPackage(release,old,changed));
        changed.packageName=APP;
        changed.versionName="1.9.4";
        assertThrows(IOException.class,()->UpdatePackage.checkPackage(release,old,changed));
        assertThrows(IOException.class,()->UpdatePackage.checkPackage(release,signed(17,a),signed(17,a)));
        assertThrows(IOException.class,()->UpdatePackage.checkPackage(release,signed(18,a),signed(17,a)));
        assertThrows(IOException.class,()->UpdatePackage.checkPackage(
                parse(manifest().put("minSdk",Build.VERSION.SDK_INT+1)),old,signed(17,a)));
        if(Build.VERSION.SDK_INT>=24){
            PackageInfo higher=signed(17,a);
            higher.applicationInfo.minSdkVersion=24;
            assertThrows(IOException.class,()->UpdatePackage.checkPackage(release,old,higher));
        }
        if(Build.VERSION.SDK_INT>=28){
            PackageInfo rotated=signed(17,b);
            shadowOf(rotated.signingInfo).setPastSigningCertificates(new Signature[]{a,b});
            assertThrows(IOException.class,()->UpdatePackage.checkPackage(release,old,rotated));
            PackageInfo major=signed(17,a);
            major.setLongVersionCode((1L<<32)+17);
            assertThrows(IOException.class,()->UpdatePackage.checkPackage(release,old,major));
        }
    }
}
