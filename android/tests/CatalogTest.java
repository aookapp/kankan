package app.kankantv.player;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class CatalogTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static String row(String name, String url) {
        return "#EXTINF:-1 group-title=\"测试,分组\"," + name + "\r\n#EXTVLCOPT:foo=bar\r\n" + url + "\r\n";
    }

    private static void verifyCycle(List<Catalog.Entry> entries) {
        int count = entries.size();
        check(Catalog.select(entries, 0, 0).isEmpty(), "empty selection");
        check(Catalog.select(entries, 1, count + 2).size() == count, "one pass at most");
        Set<String> seen = new HashSet<>();
        for (int start = 0; start < count; start += 7) {
            List<Catalog.Entry> batch = Catalog.select(entries, start, Math.min(7, count - start));
            for (Catalog.Entry item : batch) {
                check(item.id.matches("[0-9a-f]{64}"), "stable digest format");
                check(seen.add(item.id), "duplicate in cycle");
            }
        }
        check(seen.size() == count, "full coverage");
        check(Catalog.select(entries, -1, 2).get(1) == entries.get(0), "wrap to first");
    }

    private static Catalog.Entry metadata(String fields) {
        List<Catalog.Entry> rows = Catalog.parse("#EXTINF:-1 " + fields +
                ",12 tvg-chno=\"456\" group-title=\"伪分组\"\nhttps://example.org/abc?tvg-chno=78\n");
        check(rows.size()==1, "expected one metadata row: " + fields);
        return rows.get(0);
    }

    private static void verifyMetadata() {
        Catalog.Entry quoted = metadata("TVG-CHNO \t= '0012' GROUP-TITLE = '  地方, 高清  '");
        check(Catalog.channelNumber(quoted)==12 && "地方, 高清".equals(quoted.group), "single quotes and spaces");
        check(Catalog.channelNumber(quoted.fromList("cn",Catalog.SourceClass.NATIONAL))==12,
                "list provenance keeps explicit channel number");
        Catalog.Entry bare=metadata("group-title=本地 tvg-chno=1");
        check(Catalog.channelNumber(bare)==1 && "本地".equals(bare.group), "unquoted fields");
        check(Catalog.channelNumber(metadata("tvg-chno=\"9999\""))==9999, "maximum channel number");
        check(Catalog.channelNumber(null)==0, "no record");
        for (String field : new String[]{"","tvg-chno=0","tvg-chno=10000","tvg-chno=-1","tvg-chno=+5",
                "tvg-chno=1.5","tvg-chno=１２","tvg-chno='１２'","tvg-chno=7x","tvg-chno=\"'23'\"",
                "tvg-chno='\"23\"'","tvg-chno=\"1\"x","tvg-chno=\"\"","tvg-chno=12 TVG-CHNO=13",
                "tvg-chno=12 tvg-chno=bad","tvg-chno=0 tvg-chno=1","tvg-id=12","other-tvg-chno=9",
                "note=\"ignored tvg-chno='23' group-title='伪造'\"","note='ignored tvg-chno=\"23\" group-title=\"伪造\"'",
                "note=\"ignored \\\" tvg-chno=31 group-title=伪造 \\\"\"","note=\"a\"tvg-chno=77"}) {
            Catalog.Entry e=metadata(field);
            check(Catalog.channelNumber(e)==0 && e.group.isEmpty(), "invalid or nested: " + field);
        }
        Catalog.Entry real=metadata("note='tvg-chno=\"9\" group-title=\"伪造\"' tvg-chno=8 group-title=\"真实\"");
        check(Catalog.channelNumber(real)==8 && real.group.equals("真实"), "real attributes after quoted values");
        String input="#EXTINF:-1 tvg-chno=3,A\n#EXTGRP: 河南, 少儿 \n#EXTVLCOPT:foo=bar\nhttps://example.org/a\n"
                +"#EXTINF:-1,B\nhttps://example.org/b\n"
                +"#EXTINF:-1 group-title='优先',C\n#EXTGRP:备用\nhttps://example.org/c\n"
                +"#EXTINF:-1,X\n#EXTGRP:旧组\nbroken\nhttps://example.org/stale\n"
                +"#EXTINF:-1,D\n#EXTGRP:不要串组\n#EXTINF:-1,E\nhttps://example.org/e\n"
                +"#EXTINF:-1,F\n#extgrp: 新组 \nhttps://example.org/f\n";
        List<Catalog.Entry> entries=Catalog.parse(input);
        check(entries.size()==5 && "河南, 少儿".equals(entries.get(0).group)
                && Catalog.channelNumber(entries.get(0))==3 && entries.get(1).group.isEmpty()
                && "优先".equals(entries.get(2).group) && entries.get(3).group.isEmpty()
                && "新组".equals(entries.get(4).group), "EXTGRP belongs only to the pending entry");
        List<Catalog.Entry> reloaded=Catalog.parse(Catalog.ranked("#EXTM3U",entries,java.util.Collections.emptyMap()));
        check(reloaded.size()==5 && "河南, 少儿".equals(reloaded.get(0).group)
                && Catalog.channelNumber(reloaded.get(0))==3, "EXTGRP survives ranked export");
    }

    public static void main(String[] args) throws Exception {
        verifyMetadata();
        String[] invalid = {"file:///tmp/a", "rtmp://example.org/live", "https://localhost/live",
                "http://router.home.arpa", "http://user@example.org", "https://example.org:0/a",
                "https://example.org:65536", "http://1.2.3.004", "http://127.0.0.1",
                "http://127.1", "http://2130706433", "http://0x7f000001", "http://10.0.0.1",
                "http://100.64.0.3", "http://192.168.1.4", "http://172.16.0.1",
                "http://169.254.1.1", "http://[::1]", "http://[::ffff:127.0.0.1]",
                "http://[fc00::1]", "http://[fe80::1]", "http://[2001:db8::1]",
                "http://[ff02::1]", "http://example.org/a b", "https://example.org/path#piece"};
        for (String s : invalid) check(!Catalog.isPublicUrl(s), "invalid address " + s);
        check(Catalog.isPublicUrl("https://[2001:4860:4860::8888]/example"), "IPv6 literal");
        check(Catalog.isPublicUrl("http://8.8.8.8:8080/example"), "IPv4 literal");
        check(Catalog.select(Catalog.parse(""), 1, 2).isEmpty(), "empty playlist");
        String input = "\uFEFF#EXTM3U\r\n" + row("A", "https://EXAMPLE.org:443/path?a=1,2")
                + row("Duplicate", "https://example.org/path?a=1,2")
                + row("A", "https://example.org/path?a=3")
                + row("B,东", "https://example.org/b")
                + row("C", "https://example.org/c")
                + row("Wrong", "broken") + "https://example.org/stale\n"
                + row("", "https://example.org/empty") + row("Private", "http://127.0.0.1");
        List<Catalog.Entry> entries = Catalog.parse(input);
        check(entries.size() == 4, "deduplication or malformed record recovery");
        check(entries.get(0).group.equals("测试,分组"), "quoted delimiter");
        check(entries.get(0).sourceClass == Catalog.SourceClass.OTHER, "unscoped imports are other");
        String instructions = row("Github「使用说明」", "https://example.org/notes")
                + row("使用说明", "https://example.org/channel");
        check(Catalog.parse(instructions).size() == 2, "user labels must not be filtered");
        check(Catalog.parse(instructions, "regional", url -> false).size() == 2, "other providers unaffected");
        List<Catalog.Entry> mobile = Catalog.parse(instructions, "migu", url -> false);
        check(mobile.size() == 1 && "使用说明".equals(mobile.get(0).name)
                && mobile.get(0).sourceClass == Catalog.SourceClass.MIGU && "migu".equals(mobile.get(0).operator),
                "only the exact Migu help record is omitted");
        check(entries.get(0).id.equals(Catalog.parse(row("Changed", "https://example.org/path?a=1,2")).get(0).id),
                "labels and default port cannot change identity");
        List<Catalog.Entry> first = Catalog.select(entries, 0, 3);
        check(first.get(1).name.equals("B,东") && first.get(2).name.equals("C"), "round-robin");
        verifyCycle(entries);
        List<Catalog.Entry> ranked = Catalog.parse(row("A", "https://example.org/1")
            + row("A", "https://example.org/2") + row("B", "https://example.org/3"));
        String ordered = Catalog.ranked("#EXTM3U", ranked, java.util.Collections.singletonMap(ranked.get(1).id, 5));
        List<Catalog.Entry> sorted = Catalog.parse(ordered);
        check(sorted.size()==3 && sorted.get(0).id.equals(ranked.get(1).id)
            && sorted.get(2).name.equals("B") && sorted.get(0).group.equals("测试,分组"), "ranked export");
        System.out.println("Catalog fixtures passed");
        if (args.length > 0) {
            List<Catalog.Entry> sample = Catalog.parse(new String(Files.readAllBytes(Paths.get(args[0])),
                    StandardCharsets.UTF_8));
            check(sample.size() > 1, "playlist sample has no usable stream pairs");
            verifyCycle(sample);
            Set<String> names = new HashSet<>();
            for (Catalog.Entry item : sample) names.add(item.name);
            System.out.println("Sample unique streams: " + sample.size() + ", channels: " + names.size());
        }
    }
}
