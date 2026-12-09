package io.github.thesingular.leaudiofix;

import static io.github.thesingular.leaudiofix.ModuleMain.TAG;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * Lets chosen players receive the headset's media buttons as key events over LE Audio, as they do
 * over classic Bluetooth.
 *
 * <p>Over classic Bluetooth a headset button arrives as an AVRCP command, and the Bluetooth app
 * turns it into a media key event. A player may interpret that event as it likes: an audiobook
 * player can make "next" jump ahead by half a minute. Over LE Audio the button arrives as a Media
 * Control Service request, and {@code MediaControlProfile.onMediaControlRequest} calls the player's
 * transport control instead ("skip to next"). The same player treats that as a change of chapter.
 *
 * <p>The phone's {@code MediaControlProfile} already knows the other way. For a player whose
 * package is in its field {@code needAvrcpControlPackages} it sends the key event that classic
 * Bluetooth would send. The stock list holds a single player. This hook adds the players below to
 * that list when the object is created. The stock code reads the field on every request, so
 * nothing else has to change and no method has to be hooked.
 *
 * <p>For a listed player the stock code also takes the playback state that it reports to the
 * headset from another place, the player list that AVRCP uses.
 */
final class MediaKeyPlayersHook {
    private static final String MEDIA_CONTROL = "com.android.bluetooth.mcp.MediaControlProfile";
    private static final String PLAYERS = "needAvrcpControlPackages";

    /** Players that handle the headset's buttons themselves when they arrive as key events. */
    static final String[] KEY_EVENT_PLAYERS = {"com.audible.application"};

    private final XposedModule module;
    private final ClassLoader classLoader;

    private Field players;

    MediaKeyPlayersHook(XposedModule module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
    }

    void install() throws ReflectiveOperationException {
        Class<?> mediaControl = classLoader.loadClass(MEDIA_CONTROL);
        players = mediaControl.getDeclaredField(PLAYERS);
        if (players.getType() != String[].class) {
            throw new NoSuchFieldException(PLAYERS + " is not a list of package names");
        }
        players.setAccessible(true);

        for (Constructor<?> constructor : mediaControl.getDeclaredConstructors()) {
            module.hook(constructor).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                addPlayers(chain.getThisObject());
                return result;
            });
        }
        module.log(Log.INFO, TAG, "Ready; " + KEY_EVENT_PLAYERS.length
                + " more player(s) will get media buttons as key events over LE Audio");
    }

    /** Adds the players to the list of one MediaControlProfile object, once. */
    private void addPlayers(Object mediaControl) {
        if (mediaControl == null) return;
        try {
            List<String> merged = new ArrayList<>();
            String[] stock = (String[]) players.get(mediaControl);
            if (stock != null) {
                for (String player : stock) {
                    if (player != null) merged.add(player);
                }
            }
            List<String> added = new ArrayList<>();
            for (String player : KEY_EVENT_PLAYERS) {
                if (!containsIgnoreCase(merged, player)) {
                    merged.add(player);
                    added.add(player);
                }
            }
            if (added.isEmpty()) return; // Done already: constructors can call each other.

            // The field is final. Android lets reflection replace a final instance field.
            players.set(mediaControl, merged.toArray(new String[0]));
            String[] now = (String[]) players.get(mediaControl);
            if (now == null || now.length != merged.size()) {
                throw new IllegalStateException("the list did not change");
            }
            module.log(Log.INFO, TAG, "Key events over LE Audio for: " + String.join(", ", added));
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not add players to the key-event list", t);
        }
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        for (String entry : list) {
            if (entry.equalsIgnoreCase(value)) return true;
        }
        return false;
    }
}
