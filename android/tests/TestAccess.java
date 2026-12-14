package app.kankantv.player;

import android.content.Context;

/** Enable local features for offline fixtures without granting any upload permission. */
final class TestAccess {
    private TestAccess() {}
    static void accept(Context c){
        Node.prefs(c).edit().putInt(Terms.REVIEW,Terms.VERSION)
            .putString(Terms.SCOPE,AppConfig.consentScope(c))
            .putBoolean(Terms.TEST,true).putBoolean(Terms.GEO,true).commit();
    }
}
