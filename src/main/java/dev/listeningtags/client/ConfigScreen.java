package dev.listeningtags.client;

import static dev.listeningtags.Track.LAST_FM;
import static dev.listeningtags.Track.STATS_FM;

import dev.listeningtags.MusicApi;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * /showmymusic: two tabs in the same style as /showallmusic. Music Account changes are checked and saved together
 * (Save & connect, Done or Esc); Display changes apply and save as soon as they're clicked.
 */
public final class ConfigScreen extends ModScreen {
    private static final int ROW = 24, MUTED = 0xFF8A90A0, GOOD = 0xFF92DBAF, WARN = 0xFFE7C57E, BAD = 0xFFFFAAAA;
    private static final String[] SIZE_NAMES = {"Small", "Normal", "Large"};
    private static final int[] DISTANCES = {16, 32, 64, 128, 0};

    private record Row(String label, int y) {}

    private final List<Row> rows = new ArrayList<>();
    private boolean displayTab;
    // Music Account edits, saved together.
    private String service, profileText, keyText;
    private boolean sharing;
    private String error = "";
    private int left, right, controlX, controlWidth, nextRow, textTop;

    public ConfigScreen(Screen parent) {
        super("Show My Music", parent);
        Settings settings = ClientMod.settings;
        service = LAST_FM.equals(settings.service) ? LAST_FM : STATS_FM;
        profileText = profileLink(settings.profile, service);
        keyText = settings.lastfmApiKey;
        sharing = settings.enabled;
    }

    @Override
    protected void init() {
        int panelWidth = Math.min(380, width - 24);
        left = (width - panelWidth) / 2;
        right = left + panelWidth;
        controlWidth = Math.min(170, panelWidth / 2);
        controlX = right - controlWidth - 2;
        int half = (panelWidth - 6) / 2;
        // The selected tab is the disabled one, like the stats screen.
        button("Music Account", b -> showTab(false), left, 22, half).active = displayTab;
        button("Display", b -> showTab(true), left + half + 6, 22, half).active = !displayTab;

        rows.clear();
        nextRow = 50;
        if (displayTab) initDisplay(half); else initAccount(half);
    }

    private void showTab(boolean display) {
        displayTab = display;
        rebuildWidgets();
    }

    /** Adds a labelled row and returns the y of its control. */
    private int row(String label) {
        int y = nextRow;
        rows.add(new Row(label, y));
        nextRow += ROW + 2;
        return y + 2;
    }

    private void initAccount(int half) {
        addRenderableWidget(ClientCompat.cycle(Component::literal, service).withValues(STATS_FM, LAST_FM)
                .displayOnlyValue().create(controlX, row("Music service"), controlWidth, 20, Component.literal("Music service"),
                        (button, value) -> {
                            service = value;
                            rebuildWidgets();
                        }));

        EditBox profile = new EditBox(font, controlX, row("Profile link"), controlWidth, 20, Component.literal("Profile link"));
        profile.setMaxLength(200);
        profile.setValue(profileText);
        profile.setHint(Component.literal(service.equals(STATS_FM) ? "stats.fm/yourname" : "last.fm/user/yourname"));
        profile.setResponder(value -> profileText = value);
        addRenderableWidget(profile);
        setInitialFocus(profile);

        if (MusicApi.needsApiKey(service)) {
            EditBox key = new EditBox(font, controlX, row("Last.fm API key"), controlWidth, 20, Component.literal("Last.fm API key"));
            key.setMaxLength(64);
            key.setValue(keyText);
            //#if MC >= 1.21.9
            key.addFormatter((value, index) -> Component.literal("*".repeat(value.length())).getVisualOrderText());
            //#else
            key.setFormatter((value, index) -> Component.literal("*".repeat(value.length())).getVisualOrderText());
            //#endif
            key.setResponder(value -> keyText = value);
            addRenderableWidget(key);
        }

        addRenderableWidget(CycleButton.onOffBuilder(sharing).displayOnlyValue()
                .withTooltip(value -> Tooltip.create(Component.literal("Turn off to stop sending your song to the server.")))
                .create(controlX, row("Share my music"), controlWidth, 20, Component.literal("Share my music"), (button, value) -> sharing = value));

        textTop = nextRow + 2;
        int buttons = textTop + 62;
        button("Save & connect", b -> saveAccount(), left, buttons, half);
        button("Done", b -> onClose(), left + half + 6, buttons, half);
    }

    private void initDisplay(int half) {
        Settings settings = ClientMod.settings;
        addRenderableWidget(CycleButton.onOffBuilder(settings.showOwn).displayOnlyValue()
                .withTooltip(value -> Tooltip.create(Component.literal("The popup in first person, and the card above you in third person.")))
                .create(controlX, row("Show my card"), controlWidth, 20, Component.literal("Show my card"),
                        (button, value) -> apply(next -> next.showOwn = value)));
        addRenderableWidget(CycleButton.onOffBuilder(settings.alwaysShowPopup).displayOnlyValue()
                .withTooltip(value -> Tooltip.create(Component.literal("When off, the popup slides away 10 seconds after a song starts.")))
                .create(controlX, row("Keep popup on screen"), controlWidth, 20, Component.literal("Keep popup on screen"),
                        (button, value) -> apply(next -> next.alwaysShowPopup = value)));
        addRenderableWidget(ClientCompat.<Integer>cycle(size -> Component.literal(SIZE_NAMES[size]), settings.popupSize).withValues(0, 1, 2)
                .displayOnlyValue()
                .create(controlX, row("Popup size"), controlWidth, 20, Component.literal("Popup size"),
                        (button, value) -> apply(next -> next.popupSize = value)));
        button("Adjust Popup Position", b -> minecraft.setScreen(new PopupPositionScreen(this)), left, nextRow, right - left);
        nextRow += ROW + 2;

        addRenderableWidget(CycleButton.onOffBuilder(settings.showOthers).displayOnlyValue()
                .withTooltip(value -> Tooltip.create(Component.literal("The cards floating above other players.")))
                .create(controlX, row("Other players' cards"), controlWidth, 20, Component.literal("Other players' cards"),
                        (button, value) -> apply(next -> next.showOthers = value)));
        int distance = 0;
        for (int i = 0; i < DISTANCES.length; i++) if (DISTANCES[i] == settings.cardDistance) distance = i;
        addRenderableWidget(ClientCompat.<Integer>cycle(i -> Component.literal(DISTANCES[i] == 0 ? "No limit" : DISTANCES[i] + " blocks"), distance)
                .withValues(0, 1, 2, 3, 4).displayOnlyValue()
                .withTooltip(value -> Tooltip.create(Component.literal("How far away other players' cards are shown.")))
                .create(controlX, row("Card view distance"), controlWidth, 20, Component.literal("Card view distance"),
                        (button, value) -> apply(next -> next.cardDistance = DISTANCES[value])));

        textTop = nextRow + 2;
        button("Done", b -> onClose(), left + (right - left - half) / 2, textTop + 14, half);
    }

    private void apply(Consumer<Settings> change) {
        error = ClientMod.update(change) ? "" : Settings.SAVE_ERROR;
    }

    /** Turns a saved username back into the full link shown in the text box. */
    private static String profileLink(String name, String service) {
        if (name.isBlank() || name.contains("://")) return name;
        return (service.equals(STATS_FM) ? "https://stats.fm/" : "https://www.last.fm/user/") + name;
    }

    /** Checks and saves the Music Account tab, then reconnects. Returns false (and shows why) if something's wrong. */
    private boolean saveAccount() {
        Settings settings = ClientMod.settings;
        String key = keyText.strip();
        boolean changed = !service.equals(settings.service) || sharing != settings.enabled || !key.equals(settings.lastfmApiKey)
                || !profileText.strip().equals(profileLink(settings.profile, settings.service));
        if (!changed) return true;
        try {
            // An empty profile is allowed so players can close the screen without connecting yet.
            String name = profileText.isBlank() ? "" : Settings.profileName(profileText, service);
            if (sharing && !name.isEmpty() && MusicApi.needsApiKey(service) && !key.matches("[0-9a-fA-F]{32}")) {
                throw new IllegalArgumentException("Enter your 32-character Last.fm API key.");
            }
            if (!ClientMod.update(next -> {
                next.service = service;
                next.profile = name;
                next.lastfmApiKey = key;
                next.enabled = sharing;
            })) {
                return fail(Settings.SAVE_ERROR);
            }
            profileText = profileLink(name, service);
            error = "";
            ClientMod.changed();
            rebuildWidgets();
            return true;
        } catch (IllegalArgumentException invalid) {
            return fail(invalid.getMessage());
        }
    }

    private boolean fail(String message) {
        error = message;
        if (displayTab) showTab(false);
        return false;
    }

    /** Done and Esc both save the Music Account tab first, so typed changes aren't lost. */
    @Override
    public void onClose() {
        if (saveAccount()) super.onClose();
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(graphics, mouseX, mouseY, partialTick);
        // Rows sit behind their controls, in the stats screen's dark translucent style.
        for (Row row : rows) {
            graphics.fill(left, row.y(), right, row.y() + ROW, 0x80000000);
            graphics.drawString(font, row.label(), left + 6, row.y() + 8, LABEL_COLOR);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 8, TITLE_COLOR);
        int width = right - left;
        if (displayTab) {
            if (!error.isEmpty()) graphics.drawString(font, error, left, textTop, BAD);
            return;
        }

        String help = service.equals(LAST_FM)
                ? "Just your Last.fm username is needed. Your music app has to send Now Playing to Last.fm."
                : "Turn on Currently Playing in your stats.fm privacy settings, and keep your music app synced with stats.fm.";
        graphics.drawWordWrap(font, Component.literal(help), left, textTop, width, MUTED);

        boolean relay = ClientMod.relayAvailable();
        boolean sharingSong = ClientMod.settings.enabled && !ClientMod.settings.profile.isBlank();
        String server = !relay ? "● This server doesn't have Show My Music, so only you see your card"
                : sharingSong ? "● Connected — other players can see your song"
                : "● Not sharing — other players can't see your song";
        graphics.drawString(font, server, left, textTop + 24, relay && sharingSong ? GOOD : WARN);

        // Status gets two lines; anything longer is cut off with an ellipsis.
        String status = error.isEmpty() ? ClientMod.status : error;
        List<FormattedCharSequence> lines = font.split(Component.literal(status), width);
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            graphics.drawString(font, lines.get(i), left, textTop + 36 + i * 10, error.isEmpty() ? TITLE_COLOR : BAD);
        }
        if (lines.size() > 2) graphics.drawString(font, "…", right - 8, textTop + 46, TITLE_COLOR);
    }
}
