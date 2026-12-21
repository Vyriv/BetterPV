package dev.vy.betterpv.client;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import dev.vy.updater.UpdateManifest;

public final class BetterPvUpdaterPreLaunch implements PreLaunchEntrypoint {
    @Override public void onPreLaunch() {
        UpdateManifest.reserve(System.getProperties(), "betterpv");
    }
}
