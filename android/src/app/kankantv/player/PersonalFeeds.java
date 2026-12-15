package app.kankantv.player;

import android.content.Context;
import android.os.Build;
import android.util.AtomicFile;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;

/** Local playback only. No network, shared catalog changes or report records. */
final class PersonalFeeds {
    static final String GROUP = "我的频道";
    static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_FILE = 2 * MAX_BYTES, MAX_ITEMS = 64, MAX_LINES = 2000;
    private static final int MAGIC_V1 = 0x4b504601, MAGIC = 0x4b504602;
    private static final Pattern HLS = Pattern.compile("(?im)^[ \\t]*#EXT-X-(STREAM-INF|TARGETDURATION|MEDIA-SEQUENCE|ENDLIST)\\b");

    private PersonalFeeds() {}

    /** Only these messages are suitable for the editor. They contain no input data. */
    static final class Error extends IOException {
        Error(String message) { super(message); }
    }

    static final class Item {
        final String id, name, url;
        final boolean subscription;
        final int count;
        final long updated;
        private final String addressId;
        private final List<Catalog.Entry> lines;

        private Item(String id, String name, String url, long updated, List<Catalog.Entry> playlist) throws Error {
            this.id = id;
            this.subscription = playlist != null;
            this.name = name.isEmpty() ? (subscription ? "我的订阅" : "自定义频道") : name;
            this.url = url;
            this.updated = updated;
            StringBuilder direct = new StringBuilder();
            append(direct, this.name, url, GROUP, 0);
            List<Catalog.Entry> source = Catalog.parse(direct.toString());
            if (source.size() != 1) throw new Error("请填写有效的公开 HTTP 或 HTTPS 地址");
            addressId = source.get(0).id;
            lines = subscription ? playlist : source;
            count = lines.size();
        }
    }

    private static String clean(String value, int max) throws Error {
        if (value == null) return "";
        if (value.length() > max) throw new Error("名称或地址过长");
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isISOControl(ch) || ch == '\u2028' || ch == '\u2029')
                throw new Error("名称或地址不能含有换行或控制字符");
        }
        return value.trim();
    }

    // A group is display text, never an attribute fragment. A bad label cannot discard a good stream.
    private static String groupName(String raw) {
        if (raw == null || raw.length() > 128) return GROUP;
        String label = raw.trim();
        if (label.isEmpty() || label.codePointCount(0, label.length()) > 64) return GROUP;
        boolean visible = false;
        for (int i = 0; i < label.length();) {
            int ch = label.codePointAt(i);
            i += Character.charCount(ch);
            if (Character.isLetterOrDigit(ch) || Character.getType(ch) == Character.OTHER_SYMBOL) visible = true;
            else if (Character.getType(ch) != Character.NON_SPACING_MARK &&
                    " _-—+＋·.,，、:：&/|()（）[]【】".indexOf(ch) < 0) return GROUP;
        }
        return visible ? label : GROUP;
    }

    // Only rebuild approved display metadata. Never replay provider directives or external assets.
    private static void append(StringBuilder text, String name, String url, String group, int number) throws Error {
        String title = clean(name, 256);
        String address = clean(url, 8192);
        if (title.isEmpty() || !Catalog.isPublicUrl(address))
            throw new Error("仅支持公开的 HTTP 或 HTTPS 地址");
        text.append("#EXTINF:-1 group-title=\"").append(groupName(group)).append('"');
        if (number > 0 && number <= 9999) text.append(" tvg-chno=\"").append(number).append('"');
        text.append(',').append(title).append('\n').append(address).append('\n');
    }

    private static List<Catalog.Entry> parse(byte[] bytes) throws Error {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES)
            throw new Error("请提供不超过 1 MB 的 M3U 订阅");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().trim();
        } catch (CharacterCodingException ignored) {
            throw new Error("请使用 UTF-8 编码的 M3U 订阅");
        }
        if (text.startsWith("\uFEFF")) text = text.substring(1).trim();
        if (text.length() < 8 || !text.regionMatches(true, 0, "#EXTM3U", 0, 7)
                || !Character.isWhitespace(text.charAt(7))) throw new Error("未找到有效的 M3U 订阅");
        if (HLS.matcher(text).find()) throw new Error("这是 HLS 播放地址，请选择单条直播");
        // Limit the number of split fields before asking the parser to allocate them.
        int breaks = 0;
        for (int i = 0; i < text.length(); i++) {
            if ((text.charAt(i) == '\n' || text.charAt(i) == '\r') && ++breaks > MAX_LINES * 16)
                throw new Error("订阅行数过多，请精简列表");
        }
        List<Catalog.Entry> parsed = Catalog.parse(text);
        if (parsed.isEmpty()) throw new Error("订阅中没有可用的公开直播地址");
        if (parsed.size() > MAX_LINES) throw new Error("个人频道最多保存 2,000 条线路");
        StringBuilder cleaned = new StringBuilder();
        for (Catalog.Entry entry : parsed)
            append(cleaned, entry.name, entry.url, entry.group, Catalog.channelNumber(entry));
        List<Catalog.Entry> lines = Catalog.parse(cleaned.toString());
        if (lines.size() != parsed.size()) throw new Error("未能完整读取订阅，原内容已保留");
        return lines;
    }

    private static File file(Context c) throws IOException {
        File parent = c.getNoBackupFilesDir();
        if (parent == null) throw new IOException();
        return new File(parent, "personal-feeds.bin");
    }

    private static final class Snapshot {
        final File file;
        final long length, modified;
        final List<Item> items;
        final List<Catalog.Entry> entries;
        Snapshot(File file, List<Item> all) {
            this.file = file;
            length = file.length();
            modified = file.lastModified();
            items = Collections.unmodifiableList(all);
            entries = combine(items);
        }
        static List<Catalog.Entry> combine(List<Item> all) {
            List<Catalog.Entry> lines = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Item item : all) for (Catalog.Entry line : item.lines) {
                if (seen.add(line.id)) lines.add(line);
            }
            return Collections.unmodifiableList(lines);
        }
    }

    private static final class Damaged extends IOException {}

    private static Snapshot cached;
    private static synchronized Snapshot current(Context c) throws IOException {
        File source = file(c);
        if (cached != null && cached.file.equals(source) && cached.length == source.length()
                && cached.modified == source.lastModified()) return cached;
        cached = null;
        cached = new Snapshot(source, load(source));
        return cached;
    }

    // A failure to open, read or close the file never authorizes quarantining it.
    // AtomicFile also restores interrupted writes on Android 6 and 7.
    private static List<Item> load(File source) throws IOException {
        byte[] data;
        try (FileInputStream stream = new AtomicFile(source).openRead()) {
            if (!source.isFile()) throw new IOException();
            long size = stream.getChannel().size();
            if (size > MAX_FILE) throw new Damaged();
            data = new byte[(int)size];
            new DataInputStream(stream).readFully(data);
            if (stream.read() != -1) throw new IOException();
        } catch (FileNotFoundException absent) {
            if (source.exists()) throw absent;
            return Collections.emptyList();
        }

        try { return decode(data); }
        catch (IOException invalidContents) { throw new Damaged(); }
    }

    private static List<Item> decode(byte[] data) throws IOException {
        if (data.length < 12) throw new IOException();
        CRC32 check = new CRC32();
        check.update(data, 0, data.length - 4);
        if ((int)check.getValue() != ByteBuffer.wrap(data).getInt(data.length - 4)) throw new IOException();
        List<Item> result = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data, 0, data.length - 4))) {
            int version = in.readInt();
            if (version != MAGIC && version != MAGIC_V1) throw new IOException();
            int items = in.readInt(), total = 0;
            if (items < 0 || items > MAX_ITEMS) throw new IOException();
            for (int i = 0; i < items; i++) {
                String id = in.readUTF(), name = in.readUTF(), url = in.readUTF();
                long updated = in.readLong();
                int count = in.readInt(); // zero denotes a single live address
                if (count < 0 || Math.max(1, count) > MAX_LINES - total || updated == Long.MAX_VALUE) throw new IOException();
                total += Math.max(1, count);
                List<Catalog.Entry> lines = null;
                if (count > 0) {
                    StringBuilder text = new StringBuilder();
                    for (int n = 0; n < count; n++) {
                        String title = in.readUTF(), address = in.readUTF();
                        String group = version == MAGIC ? in.readUTF() : "";
                        int number = version == MAGIC ? in.readUnsignedShort() : 0;
                        if (number > 9999 || (!group.isEmpty() && !group.equals(groupName(group))))
                            throw new IOException();
                        append(text, title, address, group, number);
                    }
                    lines = Catalog.parse(text.toString());
                    if (lines.size() != count) throw new IOException();
                }
                result.add(new Item(id, name, url, updated, lines));
            }
            if (in.read() != -1) throw new IOException();
        }
        return result;
    }

    static boolean damaged(Context c) {
        try { current(c); }
        catch (Damaged invalid) { return true; }
        catch (IOException | SecurityException unavailable) { return false; }
        return false;
    }

    /** Call only after confirmation. A missing file is the normal, empty initial state. */
    static synchronized boolean recover(Context c) throws IOException {
        try {
            File source = file(c);
            long length = source.length(), modified = source.lastModified();
            cached = null;
            try {
                // Do not trust a stale damage prompt. Recheck disk even if its timestamp is unchanged.
                cached = new Snapshot(source, load(source));
                return false;
            } catch (Damaged invalid) {
                if (!source.isFile() || source.length() != length || source.lastModified() != modified) return false;
                File backup = new File(source.getParentFile(), "personal-feeds-damaged-" + UUID.randomUUID() + ".bin");
                if (backup.exists() || !source.renameTo(backup)) throw new IOException();
                return true;
            }
        } catch (SecurityException unavailable) {
            throw new IOException();
        }
    }

    private static void store(Context c, List<Item> all) throws IOException {
        if (all.size() > MAX_ITEMS) throw new Error("最多保存 64 个直播或订阅地址");
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        CRC32 check = new CRC32();
        try (DataOutputStream out = new DataOutputStream(new CheckedOutputStream(buffer, check))) {
            out.writeInt(MAGIC);
            out.writeInt(all.size());
            int total = 0;
            for (Item item : all) {
                total += item.count;
                if (total > MAX_LINES) throw new Error("个人频道最多保存 2,000 条线路");
                out.writeUTF(item.id);
                out.writeUTF(item.name);
                out.writeUTF(item.url);
                out.writeLong(item.updated);
                out.writeInt(item.subscription ? item.count : 0);
                if (item.subscription) for (Catalog.Entry entry : item.lines) {
                    out.writeUTF(entry.name);
                    out.writeUTF(entry.url);
                    out.writeUTF(GROUP.equals(entry.group) ? "" : entry.group);
                    out.writeShort(Catalog.channelNumber(entry));
                }
                if (buffer.size() > MAX_FILE - 4) throw new Error("个人频道数据超过 2 MB，请先精简订阅");
            }
            out.writeInt((int)check.getValue());
        }
        File target = file(c);
        if (Build.VERSION.SDK_INT >= 26) Lists.replace(c, target, buffer.toByteArray());
        else {
            // File.renameTo cannot replace existing files on all legacy platforms.
            AtomicFile atomic = new AtomicFile(target);
            FileOutputStream out = atomic.startWrite();
            try {
                buffer.writeTo(out);
                out.getFD().sync();
                atomic.finishWrite(out);
            } catch (IOException failure) {
                atomic.failWrite(out);
                throw failure;
            }
        }
        cached = new Snapshot(target, all);
    }

    private static Item find(List<Item> all, String id) {
        for (Item item : all) if (item.id.equals(id)) return item;
        return null;
    }

    static List<Item> items(Context c) {
        try { return current(c).items; }
        catch (IOException | SecurityException ignored) { return Collections.emptyList(); }
    }

    static List<Catalog.Entry> playback(Context c) {
        try {
            Snapshot data = current(c);
            List<Item> lists = PersonalLineup.ordered(c, data.items);
            return lists == data.items ? data.entries : Snapshot.combine(lists);
        }
        catch (IOException | SecurityException ignored) { return Collections.emptyList(); }
    }

    static String firstId(Context c, String itemId) {
        Item item = find(items(c), itemId);
        return item == null ? null : item.lines.get(0).id;
    }

    private static String displayName(List<Item> items,Item old,String name,boolean subscription) throws Error {
        String clean=clean(name,256);
        if(!clean.isEmpty())return clean;
        String base=subscription?"我的订阅":"自定义频道";
        Set<String> existing=new HashSet<>();
        for(Item item:items)if(item!=old)existing.add(item.name);
        String result=base;
        for(int suffix=2;existing.contains(result);suffix++)result=base+" "+suffix;
        return result;
    }

    static synchronized Item save(Context c, String id, String name, String url, boolean subscription,
                                  byte[] bytes) throws IOException {
        List<Item> all = new ArrayList<>(current(c).items);
        Item old = find(all, id);
        if (id != null && old == null) throw new Error("该地址已删除，请重新添加");
        String address = clean(url, 8192);
        List<Catalog.Entry> lines = null;
        if (subscription) {
            if (bytes == null && old != null && old.subscription && old.url.equals(address)) lines = old.lines;
            else lines = parse(bytes);
        }
        long now = System.currentTimeMillis();
        Item item = new Item(old == null ? UUID.randomUUID().toString() : old.id, displayName(all,old,name,subscription),
                address, old == null ? now : Math.max(now, old.updated + 1), lines);
        for (Item other : all) {
            if (other != old && other.addressId.equals(item.addressId)) throw new Error("该地址已添加");
        }
        if (old == null) all.add(item);
        else all.set(all.indexOf(old), item);
        store(c, all);
        return item;
    }

    static synchronized void remove(Context c, String id) throws IOException {
        List<Item> all = new ArrayList<>(current(c).items);
        Item item = find(all, id);
        if (item != null) { all.remove(item); store(c, all); }
    }

    static synchronized boolean refresh(Context c, Item expected, byte[] bytes) throws IOException {
        if (expected == null || !expected.subscription) return false;
        Item saved = find(current(c).items, expected.id);
        if (saved == null || saved.updated != expected.updated || !saved.subscription
                || !saved.url.equals(expected.url)) return false;
        if (bytes == null) throw new Error("未获取到新的订阅，原内容已保留");
        save(c, saved.id, saved.name, saved.url, true, bytes);
        return true;
    }
}
