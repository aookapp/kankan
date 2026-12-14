package app.kankantv.player;

import java.io.ByteArrayOutputStream;
import java.util.List;

/** Read one M3U from stdin. Emits only aggregate counts, never contacts stream hosts. */
public final class RegionalCatalogCheck {
    public static void main(String[] args) throws Exception {
        String host=args.length>2?args[2]:"cdn.example.org";
        CarrierDirectory.activate(CarrierDirectory.decode(java.util.Collections.singleton(host),
                java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args.length>1?args[1]:"regions.json"))));
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        byte[] block=new byte[16384];
        for(int n;(n=System.in.read(block))!=-1;){
            if(data.size()+n>1048576)throw new IllegalArgumentException("Too large");
            data.write(block,0,n);
        }
        List<Catalog.Entry> rows=CarrierDirectory.parse(args[0],data.toByteArray());
        int rtsp=0, dedicated=0, http=0;
        for(Catalog.Entry row:rows){
            if(!args[0].equals(row.operator))throw new AssertionError();
            if(Catalog.isPublicUrl(row.url))http++;
            else if(row.url.startsWith("rtsp://"))rtsp++;
            else dedicated++;
        }
        System.out.println(rows.size()+" "+http+" "+dedicated+" "+rtsp);
    }
}
