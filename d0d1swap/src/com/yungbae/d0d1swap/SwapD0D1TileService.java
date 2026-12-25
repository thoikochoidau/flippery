package com.yungbae.d0d1swap;

import android.content.Intent;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Backup Quick Settings tile ("Swap D0/D1") for Inner & Cover QS tile grids.
 * Broadcasts to SwapD0D1Hook inside com.android.systemui, which holds CONTROL_DEVICE_STATE.
 */
public class SwapD0D1TileService extends TileService {

    public static final String ACTION_TOGGLE = "com.yungbae.d0d1swap.ACTION_TOGGLE";

    @Override
    public void onStartListening() {
        super.onStartListening();
        Tile tile = getQsTile();
        if (tile != null) {
            tile.setLabel("Swap D0/D1");
            tile.setState(Tile.STATE_INACTIVE);
            tile.updateTile();
        }
    }

    @Override
    public void onClick() {
        super.onClick();
        try {
            Intent i = new Intent(ACTION_TOGGLE);
            i.setPackage("com.android.systemui");
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }
}
