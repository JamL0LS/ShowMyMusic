package dev.listeningtags.fabric;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import dev.listeningtags.client.ClientMod;

/** Adds the settings button to Mod Menu's mod list. Mod Menu is optional; without it this class is never loaded. */
public final class ModMenuEntry implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return ClientMod::settingsScreen;
    }
}
