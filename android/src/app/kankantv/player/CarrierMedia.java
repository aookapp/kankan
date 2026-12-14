package app.kankantv.player;

import android.content.Context;
import android.net.Network;

import java.net.InetAddress;
import java.util.Objects;

/** Playback-only exception for reviewed IPTV origins. It is never used by
 * link checking, imports, report uploads, EPG downloads or logo loading. */
final class CarrierMedia {
    private CarrierMedia() {}

    static boolean allowed(Context c, Network network, Catalog.Entry item, String raw) {
        if (network == null || !network.equals(Node.viewNetwork(c))) return false;
        if (item == null || item.operator == null) {
            if (item != null && item.sourceClass == Catalog.SourceClass.LOCAL && !network.equals(Node.wifi(c)))
                return false;
            return Catalog.isPublicUrl(raw);
        }
        if (!Regional.accepts(c, network, item.operator)) return false;
        if (item.url.regionMatches(true, 0, "rtsp:", 0, 5))
            return raw.equals(item.url) && CarrierDirectory.pinned(item.operator, raw);
        if (Catalog.isPublicUrl(raw)) return true;
        return sameProviderOrigin(item, raw);
    }

    private static boolean sameProviderOrigin(Catalog.Entry item, String raw) {
        return item != null && item.operator != null && CarrierDirectory.pinned(item.operator, item.url)
            && Objects.equals(CarrierDirectory.origin(item.url), CarrierDirectory.origin(raw));
    }

    static boolean addressAllowed(Catalog.Entry item, String raw, InetAddress ip) {
        if (Catalog.isPublicAddress(ip)) return true;
        if (ip == null || !sameProviderOrigin(item, raw)) return false;
        byte[] bytes = ip.getAddress();
        if (bytes.length != 4) return false;
        int a = bytes[0] & 255, b = bytes[1] & 255;
        return a == 10 || (a == 100 && b >= 64 && b <= 127);
    }
}
