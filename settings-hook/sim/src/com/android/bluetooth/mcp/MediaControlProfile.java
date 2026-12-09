package com.android.bluetooth.mcp;

/**
 * Model of the one decision in the Bluetooth app's {@code MediaControlProfile} that
 * {@code MediaKeyPlayersHook} changes, written for this simulation. It is not the firmware's code.
 *
 * <p>Behaviour that is modelled: a "next track" request from the headset is carried out as a
 * media key event when the active player's package is on a list that the object holds in a
 * field, and through the player's transport control otherwise. Package names are compared
 * without regard to case.
 *
 * <p>The field carries the stock name, because the hook looks it up by reflection. On the phone
 * it is final, which Android lets reflection replace. It is not final here, because newer Java
 * runtimes are moving towards refusing that, and the simulation must run on them.
 */
public class MediaControlProfile {
    /** Stands for the single player on the stock list. */
    public static final String STOCK_PLAYER = "com.example.stockplayer";

    // Read and replaced by the hook.
    public String[] needAvrcpControlPackages = {STOCK_PLAYER};

    // Simulated environment, set by the scenarios.
    public String activePlayer;

    // Checked by the scenarios.
    public int keyEvents;
    public int transportControls;

    /** A Next Track request from the headset. */
    public void nextTrack() {
        if (onKeyEventList(activePlayer)) {
            keyEvents++;
        } else {
            transportControls++;
        }
    }

    private boolean onKeyEventList(String player) {
        if (player == null) return false;
        for (String listed : needAvrcpControlPackages) {
            if (listed.equalsIgnoreCase(player)) return true;
        }
        return false;
    }
}
