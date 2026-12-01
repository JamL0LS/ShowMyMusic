SHOW MY MUSIC 1.4.4
Minecraft 1.21.1 | NeoForge 21.1.219 or newer 21.1.x | Java 21

INSTALL
1. Replace the old Show My Music JAR in your instance's mods folder with
   show-my-music-neoforge-1.21.1-1.4.4.jar.
2. For multiplayer sharing, put the same JAR in the server's mods folder.
   Players who want to see/share cards also need the mod. Players without it
   can still join, but will not see the cards.
3. Open the in-game Mods menu > Show My Music > Config.
   You can also use /showmymusic in a world, or set a key for it in
   Options > Controls > Key Binds > Show My Music (unbound by default).
   /showallmusic opens everyone's listening stats on the server; it can
   also get a key there.
4. On the Music Account tab, pick stats.fm or Last.fm, paste your profile
   link and turn Share my music on. Click Save & connect to check it.
5. The Display tab sets Show my card, Keep popup on screen, Popup size,
   Other players' cards and Card view distance. These save as you click.
   Adjust Popup Position shows the popup over the game so you can drag it.

STATS.FM
Paste your full stats.fm profile link, for example https://stats.fm/hosps.
The link is remembered and shown again when you reopen the config screen.
Existing saved usernames continue to work. Last.fm remains available in the
Service selector.
Enable Currently Playing in stats.fm privacy settings. Your music app must be
connected and syncing with stats.fm. No API key or password is required.

LAST.FM
Enter your Last.fm username or https://www.last.fm/user/USERNAME.
This release uses the Show My Music gateway. Players do not enter an API key
or password, in singleplayer or multiplayer. Your music app/scrobbler must
submit Now Playing to Last.fm.
The Last.fm application key is stored as a Cloudflare Worker secret. The JAR,
source ZIP and gateway responses contain no application key. The mod sends
only the public Last.fm username to the gateway and receives song metadata.
Gateway: https://show-my-music-lastfm.show-my-music-lastfm-gateway.workers.dev
Status: https://show-my-music-lastfm.show-my-music-lastfm-gateway.workers.dev/health

DISPLAY
A flat card floats above every player your client knows about, with album art,
song title and artists. Text uses Minecraft's active font, including resource-pack
font replacements and custom glyphs. Long song and artist rows scroll separately, pausing
at each end. The background uses the most frequent quantized cover color,
darkened if needed to keep white text readable.
Song changes crossfade art, text, and progress over 0.8 seconds. A soft horizontal
color gradient blends the old background into the new album color. Downloads
briefly delay the fade (up to 1.5 seconds) so the new cover can appear with it.
All movement is rendered each frame; album textures upload only when loaded.
When playback starts from idle, the card fades and slides upward from below.
Song-to-song changes stay anchored and crossfade in place.
The full card is drawn in front of player models, with layers drawn in order.
A line-of-sight check to the card center hides it behind walls.
Cards don't depend on the player model being drawn, so they still show past
entity render distance, with entity-culling mods, and with distant-terrain mods
such as Voxy. How far away you can see players is set by the server's view
distance. Terrain drawn only by Voxy does not hide cards.
With Show my card on, the overhead card is visible in third person. In first
person, playback starts and song changes trigger a popup that slides in
from the left, rests flush against the screen edge for ten seconds,
then slides out. Turn on Keep popup on screen in Display to keep the card
visible while music plays in first person. Show my card must also be on.
When a new song starts with the popup visible, it uses the overhead card's
artwork and text crossfade and background color sweep.
In Display, Adjust Popup Position hides the settings and shows the popup
over the game. Drag it up or down (or scroll, or use the arrow keys); it
stays on the left edge and inside the screen. Click Done to save it.
Cards respect hidden GUI, invisibility and team name visibility.
Missing or unsupported artwork shows a music-note placeholder.
stats.fm playback timing appears when progress and duration are available.
Repeated stats.fm timestamps keep the local timer running between polls.
Last.fm's recent-tracks endpoint has no reliable playback position, so its
cards leave out the progress bar rather than invent one.

UPDATES
stats.fm refreshes every 3 seconds after a successful response (previously 10).
This reduces the mod polling delay; stats.fm can still delay its own updates.
Last.fm refreshes every 10 seconds. The Last.fm gateway caches successful
lookups for 10 seconds to reduce duplicate requests. Last.fm and the gateway
must be reachable. Failures clear the card and retry
with increasing delays, up to two minutes. Service Retry-After headers are
honored up to ten minutes when a service asks for a longer wait. Only live activity is displayed;
Last.fm visibility follows its Now Playing marker and may lag your player.
Set Sharing OFF and save to clear your broadcast. Leaving a server also clears
it. Stale broadcasts expire after 45 seconds without updates.
Only song metadata and artwork URLs are relayed. The server never receives
API keys or profile credentials. Last.fm credentials stay on the Worker. Viewing clients download album images from
supported music-art CDNs, with byte and dimension limits.
On servers without this mod, your local third-person card still works.

BUILD FROM SOURCE
Install a Java 21 JDK and extract the source ZIP. Run:
  Windows: gradlew.bat build
  macOS/Linux: bash ./gradlew build
The JAR appears in build/libs/. Gradle downloads NeoForge and Minecraft build
dependencies on the first build. No additional library mods are required.
Source builds use the public gateway URL by default. To build against a different
Worker, set SHOW_MY_MUSIC_GATEWAY_URL to its HTTPS base URL before building.
  gradlew.bat selfTest
runs parser, packet round-trip, input, dominant-color, glyph clipping, marquee and
transition timing, popup timing, repeated timestamps and Retry-After checks.
  gradlew.bat selfTest --args="live USERNAME"
also verifies a currently-playing public stats.fm profile and decodes its
album image. The profile must be actively playing. Native-font rendering
requires an in-game client; headless checks do not generate card previews.
  gradlew.bat runClient
  gradlew.bat runServer
launch isolated development instances.

VERIFICATION
Compiled for Java 21 against Minecraft 1.21.1 / NeoForge 21.1.219.
Automated checks passed. An actual public stats.fm profile and its album image
were fetched and decoded successfully. A dedicated development server loaded
the mod, reached its ready state, and shut down cleanly.
The deployed Cloudflare gateway passed HTTPS/configuration checks from both
Node and the Java mod client. Key-isolation, cache, rate-limit and redirect tests
passed. During final testing Last.fm returned error 8 / HTTP 500 from recent-track
requests; the gateway safely reports temporary unavailability (503). Live song
retrieval through Last.fm is not yet verified, and the mod retries automatically.
Playback checks cover repeated and delayed stats.fm timestamps, backward
seeks, and the end of the song. An isolated Minecraft client confirmed
that the card covers the player model when viewed from above and that
the timer advances when stats.fm repeats a timestamp. A singleplayer test
also confirmed the popup entrance and exit, the saved slider position,
and suppression in third person. The config preview and flush left edge
were verified in the client. The Account Linking and Customize menus were
tested in singleplayer, including saving each group independently. The
always-show mode was checked past the normal timeout, during song changes,
and when switching camera views. The two-player display was not retested.

API REFERENCES
https://www.last.fm/api/show/user.getRecentTracks
https://www.last.fm/api/intro
https://api.stats.fm/swagger/
https://docs.neoforged.net/docs/1.21.1/networking/payload/

LICENSE
Mod source is MIT licensed. Gradle wrapper files use Apache 2.0; see
GRADLE_WRAPPER_LICENSE.txt. Minecraft and NeoForge dependencies are downloaded
by Gradle, rather than redistributed in the source ZIP. Album artwork belongs
to its respective owners and downloads from the service at runtime.
