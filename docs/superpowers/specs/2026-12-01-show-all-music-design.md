# /showallmusic: listening stats screen

## Why

Show My Music already shows what each player is listening to right now. Players want to see what
everyone has been listening to over time on the server they share: who listens the most, who has
the widest taste, who is obsessed with one artist, and what a friend played recently. It's a social
feature for a shared server, not a replacement for Last.fm or stats.fm.

## Goals

- `/showallmusic` opens a screen with two tabs: **Players** and **Leaderboard**.
- Players tab: a scrollable list of every player with stats on this server, each row showing their
  face and name. Clicking a row expands it in place to show their totals and recent songs.
- Leaderboard tab: everyone ranked, with one button cycling the sort between listening time,
  different songs, and most plays of one artist.
- Stats are recorded by the server while players listen with sharing on, and survive restarts.
- The log stays small: bounded per player, compact on disk.

## Non-goals

- Real all-time Last.fm or stats.fm stats. The server never learns profile usernames and must not.
- Resetting or deleting stats in game. An admin can delete the data file.
- Stats on servers without the mod. The screen says there are no stats there.

## Anti-goals

- A data file that keeps growing as people listen. Every per-player collection has a cap or a
  fixed cost per entry.
- Sending a player's Last.fm or stats.fm username anywhere new.
- Recording anything while a player has sharing turned off. The server only ever hears songs a
  player chose to share, so this already holds.

## Approaches

1. **Server keeps the log in the world save (chosen).** The server already receives every shared
   song to relay the cards, so it adds up time and plays as those packets arrive and stores them as
   `SavedData`. Everyone sees the same numbers, and singleplayer works through the built-in server.
2. **Each client keeps its own log.** Rejected: a client only sees players near it, so every
   player's leaderboard would differ.
3. **External database or web service.** Rejected: hosting and accounts for something that fits
   in the world save.

## What gets counted

Decided with the user (2026-12-01 follow-up):

- **Only full plays count.** A play counts once the player has heard about 90% of the song
  (polling every 3-10 s can miss the very end, so not 100%). Skips never count.
  - stats.fm reports progress and duration, so the check uses those.
  - Last.fm has no duration. The Cloudflare gateway will add `duration` (ms) to its response by
    calling Last.fm `track.getInfo`, cached per track for weeks, so it costs about one Last.fm call
    per new song across all players. When Last.fm returns 0, fall back to: counts after 60 s on.
  - Count heard time, not the progress jump, so seeking ahead doesn't fake a full play.
  - Last.fm songs use Last.fm's own scrobble rule instead: half the song or 4 minutes, whichever
    comes first. Last.fm shows each song as playing 20-30 s late, so 90% was rarely reached.
    Changed 2026-12-04 with the user. Changed 2026-12-04 after 2:25 songs weren't counting.
- **Listening time:** time between consecutive active packets, each gap capped at 30 s, so a
  disconnect or crash adds at most 30 s. When music stops (empty-song packet) the gap clock resets.
  **Time in the Esc menu counts.** In multiplayer the server keeps running, so it already does. In
  singleplayer the built-in server freezes while paused; detect the freeze (no server ticks during
  the gap) and count the paused time if the first packet after resuming is still an active song.
- **Main artist:** for songs with several artists, stats use the first artist, displayed as
  "First Artist etc.". stats.fm returns an artist list, so the client knows the first one; Last.fm
  returns one artist string, used as-is. The main artist has to reach the server with each song,
  which changes the song packet: bump the channel version. The overhead card keeps showing all
  artists.
- **Time ranges:** 1 week, 1 month, 6 months, 1 year, all time, selectable on both tabs.
- **Different songs:** distinct songs played in the range.

## Storage (kept small)

Per player, in one `SavedData` file `data/listeningtags_stats.dat` (gzip NBT):

- **Play log for the last 365 days:** one `long` per play packing day (16 bits, days since epoch),
  artist index (16 bits, into the player's artist name table) and a 32-bit song hash. A heavy
  listener at 50 plays/day is about 150 KB/year before compression. Entries older than 365 days are
  folded into the all-time totals and dropped.
- **Daily listening time:** one int (ms, or seconds) per day for the last 366 days.
- **All-time totals:** listening ms, play count, a set of 64-bit song hashes (exact all-time
  distinct songs), and artist play counts capped at 500 (lowest count evicted when full;
  `shortcut: long tail of artists is approximate past 500, raise the cap if top-artist ties matter`).
- **Artist name table:** names referenced by the log or the all-time counts; unused names are
  removed when the log is pruned.
- **Recent songs:** last 20 songs heard for at least 30 s, or fully played if shorter (title, artist, artwork URL, time). Skipped songs show here but never count as plays.
- **Last known name.**
- Ranges up to a year are computed from the log and daily times on request; all time from totals.

## Network

Two new payloads on the existing optional channel (version stays "1"-compatible: new payload types,
existing `song` payload unchanged).

- `stats_request` (client → server): either "summary for range R" or "history for player X".
  Server ignores requests from the same player more often than once per second.
- `stats_summary` (server → client): one entry per player: UUID, name, listening ms, play count,
  different songs, top artist name, top artist plays, whether they're online.
  About 100 bytes per player.
- `stats_history` (server → client): UUID and their recent songs (up to 20).
  Fetched when a row is expanded, so the summary stays small even with many players.

## The screen

Title: **Show All Music**. Opened by `/showallmusic` on the next tick (same trick as `/showmymusic`).
If the server doesn't have the mod, the screen shows "This server isn't recording stats."

```
 ┌───────────────────────────────────────────────┐
 │                Show All Music                 │
 │  [ Players ]  [ Leaderboard ]                 │  ← selected tab is highlighted
 ├───────────────────────────────────────────────┤
 │ ☺ Hoosps          ● online         12h 30m  ▾ │  ← clicked: expanded
 │   12h 30m listened · 840 plays · 412 songs    │
 │   Most played: ELECTROCUTICA (96 plays)       │
 │   ▣ Drain — ELECTROCUTICA          2 min ago  │
 │   ▣ Train Breaks Down — Too Much…  6 min ago  │
 │   …                                           │
 │ ☺ Steve                             3h 05m  ▸ │
 │ ☺ Alex                              1h 12m  ▸ │
 └───────────────────────────────────────────────┘
```

**Players tab**
- One row per player: face (from the skin), name, green dot if online, total listening time, and an
  arrow showing whether it's expanded.
- Order: online players first, then most listening time.
- Clicking a row expands it in place and collapses any other; clicking again collapses it.
  The expanded part shows totals, most-played artist, and the recent songs with a small cover,
  "title — artist", and how long ago it started. "Loading…" until the history arrives.
- Scrolls with the mouse wheel and a scrollbar when the list is taller than the screen.

```
 ┌───────────────────────────────────────────────┐
 │                Show All Music                 │
 │  [ Players ]  [ Leaderboard ]                 │
 ├───────────────────────────────────────────────┤
 │                     [ Sort: Listening time ]  │  ← cycles: Listening time / Different songs / Top artist
 │  1  ☺ Hoosps                         12h 30m  │  ← gold
 │  2  ☺ Steve                           3h 05m  │  ← silver
 │  3  ☺ Alex                            1h 12m  │  ← bronze
 │  4  ☺ Notch                              48m  │
 └───────────────────────────────────────────────┘
```

**Leaderboard tab**
- The mockup's "Filters" box becomes one sort button that cycles, labelled with what it sorts by.
- Rows: rank, face, name, and the sorted value. For "Top artist" the value reads
  "ELECTROCUTICA · 96 plays" (or "Porter Robinson etc. · 40 plays").
- Top three ranks are gold, silver and bronze; your own row is subtly highlighted.
- Clicking a row jumps to that player expanded on the Players tab.

**Look:** matches the existing settings screens: vanilla buttons, dark translucent rows, the same
label colors as `ModScreen`. Built on `ModScreen` so Esc returns to the game and it doesn't pause.

**Faces:** online players use their skin from the tab list. Offline players are looked up with
vanilla's profile fetch by UUID and cached for the session; until it arrives (or if it fails), the
default skin for that UUID is shown.

## Constraints

- Minecraft 1.21.1 / NeoForge 21.1.x, but keep it portable: vanilla widgets and APIs only, no
  dependencies, so it moves to newer versions with the rest of the mod.
- Players without the mod can still join (the channel stays optional).
- No new data leaves the server except what it already relays: song title, artist, artwork URL.

## Left to the builder

- Exact pixel layout, row heights and colors, within the sketches above.
- Whether the expandable list is a custom scroll panel or built on a vanilla list widget
  (vanilla lists have fixed row heights, so likely custom).
- Self-tests for the counting rules (gap cap, play counting, artist cap eviction, recent-songs cap)
  and the new payload round trips, in the existing `SelfTest`.

## Calls made without asking

- Tab names kept as **Players** and **Leaderboard**; screen title **Show All Music**.
- 30 s gap cap, 20 recent songs, 500-artist cap, 90% counts as a full play (Last.fm: half or 4 min), 60 s Last.fm fallback.
- History fetched per player on expand rather than all at once.
- A range selector (1W / 1M / 6M / 1Y / All) sits next to the sort button and applies to both tabs.
