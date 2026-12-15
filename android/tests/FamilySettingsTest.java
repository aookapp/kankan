package app.kankantv.player;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},manifest=Config.NONE)
public class FamilySettingsTest {
    private Context app;
    private SharedPreferences monitor, storage;
    private static final FamilySettings.Values BASE = FamilySettings.DEFAULTS;
    private static final FamilySettings.Values HOME = BASE.withSimple(true).withDirection(false)
            .withPicture(true, PictureMode.COVER).withPicture(false, PictureMode.STRETCH);

    @Before public void resetPreferences() {
        app = RuntimeEnvironment.getApplication();
        monitor = Node.prefs(app);
        storage = app.getSharedPreferences(FamilySettings.STORE, Context.MODE_PRIVATE);
        monitor.edit().clear().commit();
        storage.edit().clear().commit();
        app.getSharedPreferences("picture_modes", Context.MODE_PRIVATE).edit().clear().commit();
    }

    private FamilySettings read() { return FamilySettings.load(app); }

    @Test public void newInstallDoesNotInventASavedHome() {
        FamilySettings first = read();
        assertEquals(BASE, first.current);
        assertNull(first.saved);
        assertFalse(first.damaged);
        assertFalse(first.restore(app));
        assertFalse(first.undo(app));
        assertTrue(storage.getAll().isEmpty());
        assertTrue(first.remember(app));
        assertEquals(BASE, read().saved);
        assertTrue(read().undo(app));
        assertNull(read().saved);
        assertFalse(read().canUndo);
    }

    @Test public void saveRestoreAndUndoKeepExactlyOnePreviousStep() {
        assertTrue(read().edit(app, HOME));
        assertTrue(read().remember(app));
        assertTrue(read().edit(app, BASE));
        assertEquals(HOME, read().saved);
        assertTrue(read().restore(app));
        assertEquals(HOME, read().current);
        assertTrue(read().undo(app));
        assertEquals(BASE, read().current);
        assertEquals(HOME, read().saved);
        assertFalse(read().undo(app));
        assertTrue(read().remember(app));
        assertEquals(BASE, read().saved);
        assertTrue(read().undo(app));
        assertEquals(HOME, read().saved);
        assertEquals(BASE, read().current);
    }

    @Test public void resetPreservesPersonalDataAndPerChannelGeometry() {
        monitor.edit().putBoolean("favoritesOnly", true).putBoolean("sharing", false)
                .putBoolean("consent", true).putString("lastStation", "last")
                .putString("personal", "mine").putString("hidden", "hidden")
                .putString("profile", "local").putString("icon", "chosen").commit();
        Map<String, ?> untouched = new HashMap<>(monitor.getAll());
        PictureMode.set(app, true, "a", PictureMode.CLASSIC, true);
        PictureMode.set(app, false, "b", PictureMode.ORIGINAL, true);
        assertTrue(read().edit(app, HOME));
        assertTrue(read().remember(app));
        assertTrue(read().defaults(app));
        assertEquals(BASE, read().current);
        assertEquals(HOME, read().saved);
        assertEquals(PictureMode.CLASSIC, PictureMode.get(app, true, "a"));
        assertEquals(PictureMode.ORIGINAL, PictureMode.get(app, false, "b"));
        assertEquals(PictureMode.FIT, PictureMode.get(app, true, "b"));
        assertTrue(read().undo(app));
        assertEquals(HOME, read().current);
        assertEquals(PictureMode.COVER, PictureMode.get(app, true, "b"));
        assertEquals(PictureMode.STRETCH, PictureMode.get(app, false, "a"));
        Map<String, ?> after = new HashMap<>(monitor.getAll());
        after.remove("simple");
        after.remove("upIncreases");
        assertEquals(untouched, after);
        assertEquals(1, storage.getAll().size());
        assertEquals("1:1:0:COVER:STRETCH", storage.getString("saved", null));
    }

    @Test public void olderFavoriteFilterSurvivesBothReadabilityTransitions() {
        assertTrue(read().edit(app, BASE.withSimple(true)));
        assertFalse(monitor.getBoolean("favoritesOnly", true));
        monitor.edit().remove("favoritesOnly").commit();
        assertTrue(read().defaults(app));
        assertTrue(monitor.getBoolean("favoritesOnly", false));
    }

    @Test public void invalidOrFutureSnapshotNeverPartiallyRestores() {
        for (String text : new String[]{"", "2:1:1:FIT:FIT", "1:2:1:FIT:FIT", "1:1:0:BAD:FIT",
                "1:1:1:FIT", "1:1:1:FIT:FIT:other"}) {
            storage.edit().putString("saved", text).putString("undo", "|||").commit();
            assertTrue(read().damaged);
            assertFalse(read().restore(app));
            assertFalse(read().undo(app));
            assertEquals(BASE, read().current);
        }
        storage.edit().putBoolean("saved", true).putInt("undo", 3).commit();
        assertTrue(read().damaged);
        assertFalse(read().canUndo);
        assertTrue(read().remember(app));
        assertEquals(BASE, read().saved);
        assertFalse(read().damaged);
    }

    @Test public void anotherEditInvalidatesOldPreviewAndUndo() {
        assertTrue(read().remember(app));
        assertTrue(read().edit(app, HOME));
        FamilySettings preview = read();
        assertTrue(preview.canUndo);
        PictureMode.set(app, false, null, PictureMode.CLASSIC, false);
        assertFalse(preview.restore(app));
        assertFalse(preview.undo(app));
        assertFalse(read().canUndo);
        assertEquals(PictureMode.CLASSIC, read().current.portrait);
        FamilySettings replace = read();
        assertTrue(read().remember(app));
        assertFalse(replace.restore(app));
    }

    @Test public void failedCheckpointCommitLeavesPreviousChoiceAndHistoryIntact() {
        assertTrue(read().remember(app));
        assertTrue(read().edit(app, HOME));
        Map<String, ?> before = new HashMap<>(storage.getAll());
        // Simulate Android updating the in-memory map then reporting a failed disk write.
        SharedPreferences broken = (SharedPreferences) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                    if (!"edit".equals(method.getName())) return method.invoke(storage, args);
                    SharedPreferences.Editor delegate = storage.edit();
                    return Proxy.newProxyInstance(getClass().getClassLoader(),
                            new Class<?>[]{SharedPreferences.Editor.class}, (editor, op, values) -> {
                                if ("commit".equals(op.getName())) { delegate.apply(); return false; }
                                Object result = op.invoke(delegate, values);
                                return result == delegate ? editor : result;
                            });
                });
        Context device = new ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return FamilySettings.STORE.equals(name) ? broken : super.getSharedPreferences(name, mode);
            }
        };
        assertFalse(read().remember(device));
        assertFalse(read().defaults(device));
        assertEquals(HOME, read().current);
        assertEquals(BASE, read().saved);
        assertEquals(before, storage.getAll());
        assertTrue(read().canUndo);
    }
}
