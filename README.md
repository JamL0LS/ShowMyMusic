# Show My Music

Show My Music puts the song you're listening to above your head. Friends see a small card with the album cover, song and artist, and it updates when your song changes. It works with stats.fm, Last.fm, ListenBrainz and the Web Scrobbler browser extension. On a server it also keeps track of what everyone has been playing, so you can see who listens the most.

## What it does

### Song cards above players

- Everyone who's sharing gets a card over their head with the cover art, song title and artists.
- The card fades between the two strongest colors of the album cover and keeps the text readable on top of them.
- Songs without a cover get their own pixel music disc, which turns like a real record. The same song has the same disc for everyone.
- Long titles and artist names scroll instead of getting cut off.
- When the song changes, the cover turns over like a record sleeve while the text and color fade into the new ones. When music starts, the card slides up into place.
- Cards have some weight. They lean back when a player runs, dip when they land and swing to a stop. **Card weight** in the settings makes that lighter or heavier, or turns it off.
- Cards are hidden behind walls, and they respect invisibility, team name tag rules and hidden HUD (F1).
- Cards stay visible on faraway players, even past the distance where the player model stops being drawn. Far away you only see the cover, closer the title, and up close the progress bar.
- When players stand close together, their cards move apart. The card you look at comes to the front.
- When two people play the same song, a matching border draws itself around both cards and both hop once. It's thinner, without the hop, if it's only the same artist. If one of them is you, a short message tells you.
- A small ×3 shows when someone has played the same song three times in a row. The number rolls over when it goes up.
- When someone skips to another part of a song, the progress bar glides there.
- The player list (Tab) shows a tiny cover next to everyone who's sharing a song. It turns over when their song changes.
- Parrots dance next to players with music on, like they do near a jukebox.
- The text uses the game's font, so it matches your resource pack.

Don't like things moving? Turn off **View Bobbing** in Minecraft's own settings and the covers, discs, borders, numbers, progress bar and leaderboard change without moving. Card weight has its own setting.

### Your own song in first person

In first person you can't see the card over your own head, so a popup shows on the left of the screen instead. It slides in when a song starts or changes and slides out after 10 seconds, or you can keep it up the whole time.

The popup comes in small, normal and large. To move it, click **Adjust Popup Position**. The settings get out of the way and you drag the real popup up or down over your game until it's where you want it.

### Listening stats for your server

Type `/showallmusic` to see what everyone on the server has been listening to. The **Players** tab lists everyone who's been listening, online players first. Click a name to see how long they've listened, how many songs they've played, their most played artist, and their recent songs with covers.

The **Leaderboard** tab ranks everyone by listening time, number of different songs, or plays of their favorite artist. The top three get gold, silver and bronze. Rows glide to their new place when the order changes.

The **Walked past** tab lists the last 50 songs you saw on other players' cards, with who played them and when. **Copy** puts the artist and title on your clipboard, so you can paste them into your music app. Only you see this list. It's saved on your computer, so songs from every server end up in it.

On the other two tabs you can look at the last week, month, six months, year, or all time. The screen updates while it's open, and there's a refresh button as well.

A play counts once you've heard about 90% of the song, so skipping through a playlist won't pad your numbers. Last.fm songs count after half the song or 4 minutes, whichever comes first, the same rule Last.fm uses for scrobbles, and ListenBrainz songs count the same way. Skipped songs still show up in your recent songs if you listened for at least 30 seconds. Stats are saved with the world and survive a restart.

## Which music service?

Use stats.fm if you can. It tells the mod exactly where you are in a song, which means:

- your card shows a progress bar with the time
- songs appear on your card sooner
- plays and listening time are tracked more accurately

Last.fm only reports what you're playing, not how far in you are. Last.fm cards have no progress bar, and play counts are more of an estimate. Last.fm also keeps showing a song as playing until it would have ended, even after you pause or stop, so your card can stay up for a bit after the music stops. If Last.fm doesn't know the song's length, your card stays up for a minute after Last.fm stops showing it.

ListenBrainz works much like Last.fm: no progress bar, and a song stays up until it would have ended, or for ten minutes if your music app didn't send its length. Covers only show when your music app sends ListenBrainz the album's MusicBrainz ID. Navidrome does; many others don't, and those songs get a music disc instead. ListenBrainz also sometimes turns apps away with a browser check. The mod keeps your song up and tries again, but a song change can show up late when that happens.

To use stats.fm, paste your profile link (like `https://stats.fm/yourname`). Turn on **Currently Playing** in your stats.fm privacy settings, and make sure your music app is synced with stats.fm.

To use Last.fm, paste your profile link or just your username. Your music app has to send **Now Playing** to Last.fm (scrobbling).

To use ListenBrainz, paste your profile link or just your username. Your music app has to send **Now Playing** to ListenBrainz.

None of them need an API key or password.

### Music in your browser: Web Scrobbler

If you listen in a browser (YouTube Music, TIDAL, SoundCloud and many more), the free [Web Scrobbler](https://web-scrobbler.com/) extension can send your songs straight to the mod. You need no account, your card changes almost at once, and it has a progress bar. The browser has to run on the same computer as the game.

1. Type `/showmymusic`, set **Music service** to **Web Scrobbler** and click **Save & connect**. Then click the address to copy it.
2. Open the options of the Web Scrobbler extension and go to **Accounts**, then **Webhook**.
3. Type any name, paste the address as **API URL** and click **Add Webhook**.
4. Play a song. If one was already playing, pause it and play it again.

If you skip to another part of a song, the progress bar is off until you pause and play again. Covers that only come from YouTube aren't shown, so those songs get a music disc.

### Not on Spotify?

stats.fm's live song only works with Spotify. If you listen in a browser, use Web Scrobbler as described above. For other apps, pick Last.fm in the mod and get your app to send what you're playing to Last.fm (or use ListenBrainz the same way, if your app supports it):

- **TIDAL:** turn on Last.fm scrobbling in TIDAL's settings.
- **YouTube Music:** it can't do this on its own. Use Web Scrobbler in a browser, or [Pano Scrobbler](https://github.com/kawaiiDango/pano-scrobbler) on Android.
- **Apple Music, Deezer, SoundCloud and others:** use the app's own Last.fm option if it has one, or one of the scrobblers above.

Once your Last.fm profile shows the song as "Scrobbling now", the mod will pick it up.

## Versions

Fabric: Minecraft 1.21.1 to 26.4. Fabric builds need Fabric API, and Mod Menu is optional.

NeoForge: Minecraft 1.21.1 to 26.4. Any NeoForge build for your Minecraft version works, except 1.21.6 needs NeoForge 21.6.16 or newer and 1.21.7 needs 21.7.1 or newer.

Use the jar that matches your game and loader, like `show-my-music-fabric-1.21.4-1.4.8.jar`. From 1.4.9 on, some neighboring versions share one jar and the name shows which: `show-my-music-fabric-1.21.6-to-1.21.8-1.4.9.jar` is for 1.21.6, 1.21.7 and 1.21.8. Minecraft 26.1 and newer need Java 25. On a server, players without the mod can still join.

## Getting started

1. In a world, type `/showmymusic`.
2. On the **Music Account** tab, pick stats.fm, Last.fm or ListenBrainz, paste your profile link, and click **Save & connect**. For Web Scrobbler, see the steps above.
3. Play some music. Your card should show up within a few seconds.

## Settings

Open the settings with `/showmymusic` or from the Mods menu.

**Music Account**
- **Music service:** stats.fm, Last.fm, ListenBrainz or Web Scrobbler
- **Profile link:** your profile on that service (Web Scrobbler shows an address to copy instead)
- **Share my music:** turn it off to stop sending your song to the server

**Display**
- **Show my card:** your popup in first person and your card in third person
- **Keep popup on screen:** keep the popup up instead of hiding it after 10 seconds
- **Popup size:** small, normal or large
- **Other players' cards:** turn off the cards above everyone else
- **Card view distance:** how far away other players' cards show up
- **Card weight:** how much the cards above players lean and swing when they move: off, light, normal or heavy
- **Adjust Popup Position:** drag the popup where you want it

## Commands and keys

| Command | What it opens |
| --- | --- |
| `/showmymusic` | Your settings |
| `/showallmusic` | Listening stats and leaderboard for the server, and the songs you walked past |

You can bind a key to each one under **Options → Controls → Key Binds → Show My Music**. Both start unbound so they don't clash with other mods.

## Privacy

The server only gets the song title, artist and cover link you're sharing. It never sees your password or your username on any music service. If you use Last.fm, the mod sends your Last.fm username to a small lookup server run for this mod, which asks Last.fm what you're playing. Your stats.fm or ListenBrainz username only goes to that service. With Web Scrobbler, the mod listens for songs on your own computer only, and only while that service is chosen and sharing is on; websites can't send it anything. Turn off **Share my music** and nothing is sent. Your card is also cleared when you leave the server.

## Changelog

### 1.4.9 (not released yet)

**New**
- Two-color cards. The card now fades between the two strongest colors of the cover. Covers with only one strong color look like before.
- Songs without a cover get their own pixel music disc instead of a grey card with a music note. The same song has the same disc for every player.
- Web Scrobbler. Songs you play in a browser (YouTube Music, TIDAL and many more) can go straight from the free Web Scrobbler extension to the mod, with no account. The README shows how to set it up.
- Cards change with distance: far away only the cover, closer the title, up close the progress bar.
- Cards of players standing close together move apart, and the one you look at comes to the front.
- Two people on the same song get a matching border on their cards, thinner for the same artist. If one of them is you, a short message tells you.
- A small ×3 on the card when someone has played the same song three times in a row. The server needs 1.4.9 for this.
- A **Walked past** tab in `/showallmusic`: the last 50 songs you saw on other players' cards, each with a **Copy** button.
- Tiny covers in the player list (Tab), next to everyone who's sharing a song.
- Cards have weight: they lean back when a player runs, dip when they land and swing to a stop. The new **Card weight** setting has Off, Light, Normal and Heavy, and starts on Normal.
- Covers turn over like a record sleeve when the song changes, on cards, in the popup and in the player list. Music discs turn like a record.
- When two people land on the same song, the border draws itself and both cards hop once. The ×3 rolls over when it goes up, and the progress bar glides after a skip.
- Leaderboard rows glide to their new place when the order changes.
- Parrots dance next to players with music on.
- Turning off **View Bobbing** in Minecraft's settings turns off these animations, except card weight and the parrots.

**Changes**
- Mostly black, white or grey album covers now give the card their bit of color, if it fills at least 5% of the cover. Before, those cards were plain black, white or grey.
- Fewer files to pick from: 23 instead of 34. Neighboring Minecraft versions that run exactly the same code now share one, like 1.21.6, 1.21.7 and 1.21.8 on Fabric.

**Fixes**
- On Fabric, cards and covers from the last server are now always cleared when you leave. Sometimes they weren't.
- On 26.3 and 26.4, a big crowd with cards no longer slows the game down so much. With 100 players in view, the game now runs about twice as fast as before.
- On 1.21.1 to 1.21.10, the first click on **Music service**, **Popup size** or **Card view distance** now goes to the next choice. It used to jump to the second one in the list.

### 1.4.8

**New**
- ListenBrainz support. Pick it under **Music service** and paste your profile link or username. Covers show when your music app sends the album's MusicBrainz ID.

**Fixes**
- A Last.fm song no longer disappears for a moment when Last.fm can't be reached for a while.
- A Last.fm cover no longer stays missing when Last.fm's picture server fails the first time.
- The help text in the settings is easier to read on older Minecraft versions.

### 1.4.7

**New**
- Fabric and NeoForge support for Minecraft 26.4.

**Fixes**
- Song updates no longer stop until you restart the game when a connection drops halfway through a lookup.
- Profile links work without `https://`, and so do `stats.fm/user/yourname` and Last.fm links with a language in them.
- One Last.fm play no longer counts twice when Last.fm briefly leaves out the song's length.
- Covers keep loading when more than 64 different ones are on screen.
- When the service can't be reached, the settings say so instead of showing "null".
- Last.fm songs no longer disappear partway through when Last.fm doesn't know the song's length or a lookup briefly fails. A song of unknown length stays up for a minute after Last.fm stops reporting it, and a different song still replaces it right away.
- NeoForge no longer refuses to load the mod on beta NeoForge builds with "requires neoforge 21.x or above". Every Minecraft version now works on its oldest NeoForge build, so you don't need the newest one.

**Changes**
- Minecraft 1.21.6 needs NeoForge 21.6.16 or newer, and 1.21.7 needs 21.7.1 or newer. Earlier builds are missing parts of NeoForge the mod uses, so NeoForge now asks you to update instead of the game crashing.
- A play needs at least 10 seconds of listening, so a modified client can no longer add fake plays every second.

### 1.4.6

**New**
- Fabric support for Minecraft 1.21.1 to 26.3 (needs Fabric API, Mod Menu optional).
- NeoForge support for Minecraft 1.21.2 to 26.3, alongside 1.21.1.
- The card's background color now comes from the most colorful part of the album cover, so colorful covers no longer get a plain grey card.

**Changes**
- Last.fm plays now count after half the song or 4 minutes, whichever comes first, the same rule Last.fm uses. Before, most Last.fm songs never reached the 90% mark and weren't counted.
- Long Last.fm songs keep showing even when Last.fm stops reporting them before they end, including songs on repeat.
- Works with older NeoForge builds for your Minecraft version, not only the newest one.
- Songs that Last.fm has no cover for now show the mod's placeholder instead of Last.fm's grey star.
- A short gap between songs now crossfades into the next song instead of fading the card out and back in.

**Fixes**
- The cover no longer disappears for a few seconds in the middle of a song.
- Songs in `/showallmusic` keep their cover when Last.fm briefly leaves it out.
- The cover's frame and the placeholder music note no longer go missing at some camera angles.

## Building

You need Java 25 to run Gradle. If Java 21 isn't installed, Gradle downloads it for the 1.21.x versions. Build one version with:

```bash
./gradlew :fabric-1.21.4:build
```

The jar ends up in `versions/fabric-1.21.4/build/libs/`. Each folder under `versions/` is one loader and Minecraft version. Some neighboring versions share one jar. It ends up in the folder of the first one, whose `gradle.properties` names the others in `also_runs_on`, and the build fails if their code ever stops matching. Shared code lives in `src/main`, and the loader entry points live in `src/fabric` and `src/neoforge`. Code that differs between versions uses `//#if MC >= 1.21.5` style blocks, which `build.gradle` resolves before compiling.

`python3 tools/test.py --all` tests every version in the real game.

`python3 tools/release.py` shows what would go to CurseForge. Add `--upload` to publish.

`gateway/worker.js` is a copy of the Cloudflare Worker that looks up Last.fm songs. The mod's build doesn't use it.

## License

MIT. See [LICENSE](LICENSE).
