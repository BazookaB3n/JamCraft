# JamCraft streaming (`/jamcraft play`)

Notes on how live streaming is wired, written as a working reference for changing playback
behaviour. Everything here describes the code as it stands today.

## What it does

`/jamcraft play <url>` plays audio straight off the internet. Nothing about the song is
written to disk: yt-dlp pulls the compressed audio to **stdout** into a memory buffer, ffmpeg
decodes that to raw PCM, and the mod feeds the PCM to a Minecraft sound channel.

The two tools are deliberately **not** piped into each other. yt-dlp must never be throttled: if
it is slowed to playback speed its connection sits idle and YouTube drops it, which showed up in
testing as `Got error: N bytes read, M more expected. Retrying (1/10)`. Buffering the compressed
stream instead is cheap - a few MiB for an entire song, against roughly 12 MB per minute for the
same audio as PCM - so the download finishes in seconds and playback never waits on the network
again.

Streaming is the only playback path. The old download-and-convert route (yt-dlp to a file,
ffmpeg to `.ogg`, play from disk) has been deleted along with its cache-clearing command, so
there is nothing on disk to manage and no second code path to keep in step.

## Files

| File | Role |
| --- | --- |
| `Commands/Play.java` | The `/jamcraft play` subcommand, also registered as `stream`. Accepts a link or a search result number. |
| `resources/LiveAudioStream.java` | The whole streaming mechanism: spawns yt-dlp + ffmpeg, buffers PCM, implements Minecraft's `AudioStream`. |
| `resources/SongRuntime.java` | `streamSong(url)` looks the title up, then `streamSong(url, title)` announces it and queues it. |
| `resources/SongManager.java` | Queue, channel handling, pause/resume/skip/volume. |
| `MusicJam/Song.java` | A queued song: the link to stream, and the title to show in chat. |
| `resources/PausableStream.java` | Wraps the attached song so pausing can feed silence instead of pausing the channel. |
| `resources/MessageHelper.java` | Prints to chat, hopping to the client thread first. |
| `MusicJam/MainJam.java` | Registers the commands and the client tick hook that drives the queue. |
| `resources/JamConfig.java` | `config/jamcraft.json`: volume, shuffle, and the chat/GUI mode switch. |
| `Screens/RadioScreen.java` | The radio panel, opened by `/jamcraft` with no subcommand. |
| `Screens/JamVolumeSlider.java` | The volume slider, shared by the radio panel and the sound options screen. |
| `Screens/SoundOptionsHook.java` | Puts that slider into Options > Music & Sounds, among the other volumes. |

## The path a song takes, and on which thread

Thread confusion is the main hazard in this code, so each step is labelled.

1. **Client thread** - `Play` command runs, calls `SongRuntime.streamSong(url)`.
2. **`JamCraft-title-lookup` thread** - `SongRuntime.getVideoTitle(url)` runs yt-dlp just for
   the title (skipped when a search result is picked, since the title is already known).
3. **Client thread** - `SongManager.PlaySong(new Song(url, title))` adds it to the queue, and
   starts it if nothing is playing (`channelHandle == null && !pending`).
4. **`JamCraft-stream-open` thread** - `openLive` constructs `LiveAudioStream`, which starts
   yt-dlp and ffmpeg as two separate processes, then `awaitPrebuffer()` waits for roughly 2
   seconds of PCM. **This is where the 2 to 3 second startup delay lives.**
   If that produces no audio (most often YouTube answering `HTTP Error 403: Forbidden`, which
   clears up on its own), `retryLater` waits `RETRY_DELAY_SECONDS` (3) on the client thread and
   runs `openLive` again with a fresh yt-dlp, up to `STREAM_ATTEMPTS` (3) in total. `pending`
   stays set the whole time, and a skip calls the retry off through `generation`. A station's
   song retries from where it has got to by then (`airedAt`), so the listener stays in step.
5. **Three threads per stream**, all daemon:
   - `JamCraft-audio-fetch` drains yt-dlp's stdout into the `compressed` queue as fast as the
     network allows. This is the thread that must never be made to wait.
   - `JamCraft-audio-decode` writes the buffered bytes into ffmpeg's stdin. Blocking here is
     fine, because nothing local times out. Closing ffmpeg's stdin is what signals end of song.
   - `JamCraft-audio-feed` reads ffmpeg's PCM in 8 KB chunks and puts frame-aligned chunks into
     the small `ready` queue that `read()` serves from.
6. **Client thread** - `acquireChannel` asks Minecraft for a `Library.Pool.STREAMING` channel.
   This is asynchronous and can hand back `null` if no channel is free.
7. **Sound engine thread** - `attach` sets volume and attenuation, calls `attachBufferStream`
   and `play()`, then sets `started`.
8. **Sound engine thread, repeatedly** - vanilla ticks the channels it owns, which calls
   `LiveAudioStream.read(size)` to refill buffers. Ours is in vanilla's `ChannelAccess`, so we
   get this for free and never have to pump buffers ourselves.
9. **Client thread, every tick** - `SongManager.tick()` (registered in `MainJam`) watches for
   the song ending and moves to the next queue entry.

Ownership note: **SongManager owns the stream, the channel only borrows it.** Minecraft closes a
channel's `AudioStream` whenever it destroys the channel, and that happens to songs that are not
over (see "Losing the channel" below), so `PausableStream.close()` deliberately does nothing.
`SongManager.releaseChannel()` is the one place that closes the `LiveAudioStream`, which kills
yt-dlp and ffmpeg; every path that drops a song goes through it.

## State in SongManager

| Field | Owner | Meaning |
| --- | --- | --- |
| `queue` | client thread | Pending songs. Plain `ArrayList`, safe only because every touch is on the client thread. |
| `channelHandle` | client thread | The active channel, or `null` when nothing is playing. |
| `pending` | client thread | True from "song chosen" until "channel attached". Stops a second channel being opened during the 2 to 3 second window. |
| `started` | sound thread writes, client reads | Set once `play()` has actually been called. |
| `finished` | either | Set when the channel reported stopped, or when loading failed. `tick()` acts on it. |
| `paused` | client thread | Mirrors what we *asked* the channel to do, not what it has done yet. |
| `liveStream` | sound thread reads, client reads | The stream before `PausableStream` wrapped it, which is what counts how far through the song it is. |
| `lastMaster` | client thread | Last master level pushed to the channel, so `tick()` can notice that slider moving. |
| `generation` | client thread | Bumped by `playNext()`. Async start-up work carries the value it began with, so a skip can throw away a result that arrived too late. |
| `current` | client thread | The song attached to the channel, for the radio screen to display. |
| `openedFrom` | client thread | Where the latest `openLive()` began, so a song still starting knows its position. |
| `currentAiredAt` | client thread | When a station's current song went on air. Times the song out while held. |
| `held`, `heldAt` | client thread | Set from leaving a server until reaching the next one, with how far in to carry on from. |

## Rules that LiveAudioStream.read() must keep

These are load-bearing. Breaking any of them produces confusing symptoms rather than errors:

1. **Never return an empty buffer unless the stream truly ended.** An empty buffer is how
   Minecraft's decoders signal end-of-file, so returning one on a slow network makes the track
   "finish" early. On starvation it returns 100 ms of silence instead.
2. **Never block.** `read()` is called on the sound engine thread; blocking there stalls *all*
   game audio. It polls the queue and gives back whatever is ready.
3. **Return a direct buffer.** `ByteBuffer.allocateDirect(...).order(nativeOrder())`. A heap
   buffer fails at the OpenAL boundary.
4. **Whole frames only.** 16-bit stereo means 4 bytes per frame, and a half frame desyncs the
   channels. The feeder aligns chunks so everything downstream stays aligned.

Tuning dials, both at the top of `LiveAudioStream`: `PREBUFFER_CHUNKS` (48 chunks, about 2 s
before playback starts) and `QUEUE_CHUNKS` (128 chunks, about 5.5 s held in memory). PCM here
runs at 192,000 bytes per second.

## Pause: why it does not use the channel's own pause

**`Channel.pause()` cannot be used from a chat command.** `Gui` calls
`SoundManager.resume()` whenever a screen closes while you are in a world, and
`SoundEngine.resume()` is implemented as `executeOnChannels(channels -> channels.forEach(
Channel::unpause))` - it unpauses *every* channel the engine owns, including ours. Running
`/jamcraft pause` closes the chat screen, so the pause is undone a frame later. The symptom is
brutal to diagnose, because OpenAL genuinely reports `AL_PAUSED` right after the call and
`/jamcraft volume 0` still works, since gain is independent of play state.

Pausing therefore takes three steps together, and each one is there for a reason:

1. **Mute the channel** (`setVolume(0)`). This is what makes the pause *instant*. OpenAL is
   already holding up to four seconds of decoded audio - vanilla queues `QUEUED_BUFFER_COUNT` (4)
   buffers of `BUFFER_DURATION_SECONDS` (1) each - and gain applies to that immediately. Vanilla's
   `resume()` never touches gain, so muting also survives it.
2. **Pause the channel.** Muting alone would let those four seconds drain away silently and lose
   them from the song. A paused source consumes nothing, so they are still there on resume.
3. **Feed silence** through `PausableStream`, and **re-pause every tick** from
   `SongManager.tick()`. Between them these cover the moment vanilla unpauses the channel: any
   audio that slips out is inaudible because the channel is muted, and anything read during that
   window is silence rather than real audio.

Resuming restores the gain and unpauses, in that order. `setVolume` deliberately skips the
channel while paused, so changing volume mid-pause cannot unmute it; `resumeSong()` applies the
new level.

This was equally broken for the old downloaded-file playback, for the same reason.

## Pause, resume and skip as they work today

- `SongManager.pauseSong()` sets `paused = true` and flips the `PausableStream` to silence.
- `SongManager.resumeSong()` clears `paused` and flips it back.
- `SongManager.skipSong()` returns `false` when there is nothing to skip, so the command can say
  so instead of claiming a skip that did not happen. It accepts `pending` as well as an open
  channel, which is what lets a song be abandoned *during* its 2 to 3 second start-up.
- `playNext()` releases the current channel, bumps `generation`, and clears `pending` and
  `paused` before starting the next song.

### How a cancelled start-up is discarded

Starting a song is a chain of hops - opener thread, `acquireChannel`, the `createHandle` future,
then `attach` - and a skip can land at any point in it. Each hop carries the `generation` it
started with and checks `stale(gen, audio)` on arrival:

- **Stale with no channel yet**: the `LiveAudioStream` is closed, which kills its yt-dlp and
  ffmpeg. Without this the skipped song would keep buffering, then start playing over the top of
  its replacement.
- **Stale holding a channel**: the channel is stopped and handed straight back, rather than
  stored in `channelHandle` where it would become a zombie the mod no longer tracks.
- **Stale and failed**: `openLive`'s error path only reports to chat and calls `playNext()` when
  `gen == generation`. Otherwise a song that failed after being skipped would eat a second entry
  off the queue and complain about a link the player had already moved past.

## Known pause and play problems

1. **`Pause` and `Resume` are the same toggle.** `Commands/Pause.java` and
   `Commands/Resume.java` have identical bodies: if paused then resume, otherwise pause. So
   `/jamcraft resume` while a song is playing *pauses* it and prints "Song paused!". `Resume`
   should only ever resume and `Pause` should only ever pause, or the toggle should live in
   `/jamcraft pause` alone and `Resume` should be dropped.

2. **Pausing during start-up is silently ignored.** `pauseSong()` returns early when
   `channelHandle == null`, which is exactly the state during the 2 to 3 second open window.
   Worse, `playNext()` sets `paused = false`, so a pause requested in that window is discarded
   and the song starts playing. A fix needs a "pause was requested" flag that `attach()`
   honours, by calling `channel.pause()` instead of leaving the channel playing.

3. ~~`paused` can be true with nothing playing.~~ **Fixed.** `playNext()` now clears `paused`
   before the `song == null` early return, so an empty queue cannot leave the flag stuck on.

4. ~~A long pause truncates a streamed song.~~ **Fixed** by buffering the compressed stream
   rather than the PCM. Pausing now stalls only ffmpeg, which is a local process with nothing to
   time out; the download has already finished. Before the rework, pausing (or even just normal
   playback, which throttled the download to about 22 KiB/s) left the connection idle long enough
   for YouTube to drop it.

5. ~~Skip cannot cancel a slow start.~~ **Fixed.** `skipSong()` now accepts `pending` as well as
   an open channel, and `generation` lets the abandoned stream be closed wherever it surfaces.
   See "How a cancelled start-up is discarded" above.

## Position, and what it would take to seek

`LiveAudioStream` counts the bytes it hands out and divides by 192,000, which is
`playedSeconds()`. Only real audio is counted: the starvation silence is skipped, because it
delays the song rather than moving through it. `SongManager.progress()` turns that into a 0 to 1
fraction against the song's length, and the radio screen's progress bar is drawn from it.

Two things to know about that number:

- **It runs ahead of what you hear.** OpenAL is holding up to four seconds of decoded audio, and
  this counts audio going into that queue rather than coming out of it. Fine for a bar, too
  coarse to seek with.
- **The length comes from yt-dlp**, as `%(duration)s` alongside the title. Anything with no
  length - a live stream most of all - reports 0, and both the bar and the clock are then left
  off rather than shown stuck at zero.

Seeking would still mean restarting the pipeline with ffmpeg's `-ss <seconds>`, and would want a
real playback position rather than this one.

## Chat mode and GUI mode

`guiMode` in `config/jamcraft.json` decides which half of the interface is live. `/jamcraft config
gui` and `/jamcraft config chat` switch it without editing the file.

- **GUI mode** (the default) keeps chat clear. `/jamcraft` opens the radio screen, and routine
  status messages are silenced.
- **Chat mode** turns the screens off. `/jamcraft` prints what is playing, the volume, the queue
  depth and the subcommand list instead.

The split lives in `MessageHelper`, which has two channels:

| Call | Shown in GUI mode | For |
| --- | --- | --- |
| `sendChatMessage` | no | Status chatter: now playing, paused, skipped, volume changed. |
| `sendAlways` | yes | Failures, and the output of commands that exist purely to print something. |

Three things ignore the setting on purpose:

1. **The volume slider in Options > Music & Sounds** is always there, in both modes.
2. **Failures** always print. Nothing else surfaces them, and a silent failure in GUI mode would
   look like the mod had simply stopped working.
3. **Search results** always print. This is the one real gap: there is no search screen, so chat
   is the only place they can go. If that matters, the fix is a results screen rather than a
   special case.

## Other behaviour worth knowing

- **Losing the channel does not lose the song.** Vanilla stops every sound, ours included,
  whenever the level changes: twice when a proxy (BungeeCord, Velocity) moves the player to
  another server (configuration starts, then the new login sets a level), once on a change of
  dimension, and on F3+T or a new audio device. `tick()` tells that apart from a real ending by
  `LiveAudioStream.ended()`, which only the final empty `read()` sets, and hands the still
  running stream to a new channel. Only the few seconds OpenAL was holding are skipped. A game
  freeze long enough to run OpenAL dry used to skip the song the same way, and now recovers too.
- **Leaving a server holds the music; reaching the next one carries on.** Fabric's play
  `DISCONNECT` only fires when the connection really closes, never on a proxy's move, and it can
  arrive on a network thread, so it only sets a flag that `StationClient.tick()` acts on before
  `SongManager.tick()` runs. Queuing a task instead would be lost: `Minecraft.disconnect()` drops
  every queued task. On the leave:
  - Local playback: `SongManager.hold()` closes the stream and keeps the song, its position, the
    queue and any pause. `carryOn()` on the next `JOIN` reopens it at that position.
  - Station listener (relay or direct): steps out of the station and rejoins it with the same
    code or address on the next `JOIN`.
  - Station host (relay or local): the station stays up for its listeners, because the host *is*
    the station. Only the end of a song advances a station, and only the owner reports it, so
    while held `tick()` times the station's song out by its length instead. A song with no known
    length (a live stream) waits for the host. On return the host resyncs to the station.
  - Server hosted station: closed, as before. It belongs to that server, so a proxy's move closes
    it too (configuration `START`).
- **The mod's audio sits outside vanilla's sound system.** The channel is not registered as a
  `SoundInstance`, so nothing applies a category volume to it and the Esc-menu pause does not
  touch it. The Master slider is wired up by hand instead: the gain sent to the channel is
  `volume * getSoundSourceVolume(MASTER)`, and `tick()` watches that value so dragging the master
  slider takes effect straight away rather than on the next song. The Music slider is still
  ignored on purpose - it is for Minecraft's own soundtrack.
- **Six entries are opened up** in `src/main/resources/jamcraft.accesswidener`: the fields
  `SoundManager.soundEngine`, `SoundEngine.channelAccess`, `Hud.chat` and
  `OptionsSubScreen.list`, plus `AbstractSelectionList.children` and the two protected row
  classes `OptionsList.AbstractEntry` and `OptionsList.Entry` that reordering the options list
  needs. If a Minecraft update renames any of them the mod fails at launch with an access widener
  error, and `gradlew build` catches it first via `validateAccessWidener`.
- **Editing that file desyncs Eclipse.** Loom hashes the widener into the *name* of the widened
  Minecraft jar, so a change writes a jar at a new path while Buildship keeps pointing at the old
  one. Eclipse then reports "the field X is not visible" for a member that `gradlew build`
  compiles fine. Fix with project > Gradle > Refresh Gradle Project.
- **yt-dlp still writes a small cache** (client ids and signatures) outside the game directory.
  Add `--no-cache-dir` to the yt-dlp arguments in `LiveAudioStream` if that matters.

## Links from a station are untrusted

A url that arrives from a radio station becomes a **command line argument to yt-dlp on every
listener's machine**. yt-dlp has options that run programs, `--exec` among them, and an argument
beginning with a dash is read as an option rather than as a link. Left unchecked, hosting a
station would be a way to run commands on everyone who tuned in.

Two things prevent it, and neither should be removed:

1. **`StationProtocol.isSafeUrl`** refuses anything that is not plainly an http or https url with
   a host, is over 512 characters, or contains whitespace or control characters. It is called in
   three places: on the host in `StationCore.queue`, on each listener in `StationClient.onState`,
   and again in the `LiveAudioStream` constructor. That last one is the important one - it is the
   single point every url in the mod passes through on its way to becoming a process argument, so
   a future caller cannot forget the check.
2. **A `--` separator** before the url in every yt-dlp invocation, which ends option parsing so
   anything after it is positional. Verified against the bundled binary: `yt-dlp --version` prints
   a version, `yt-dlp -- --version` reports that `--version` is not a valid url.

Those two stop a link from being an *instruction*. A third limits where it can *go*:

3. **`StationProtocol.isStationSource`** only accepts station links from known music sites
   (`STATION_SOURCES`: YouTube, SoundCloud, Bandcamp, Audiomack, Audius, Mixcloud, Vimeo,
   Dailymotion, Twitch) plus whatever the player added to `extraStationSources` in
   `config/jamcraft.json`. Without it a host could point every listener's yt-dlp at their own
   server and collect IP addresses, at something on the listener's own network such as their
   router, or at a file crafted to hit an ffmpeg bug. It also refuses links with a username in them
   (`https://youtube.com@evil.com/` goes to evil.com).

   It runs on the host in `StationCore.queue` and on each listener in `StationClient.onState`, and
   each listener uses **their own** list: a site one player added plays for them and is skipped,
   with one message, by everyone who did not. `/jamcraft play` is not limited by it, because what a
   player fetches for themselves is their own call. It is deliberately not in `LiveAudioStream`.

   Spotify, Apple Music, Deezer and Tidal are left out because their music is DRM protected and
   yt-dlp has no way to play it. A station link that cannot play stalls the station, since only the
   owner's client advances it and it never gets an end to report.

`src/test/java/.../StationProtocolCheck.java` is a runnable check for 1 and 3, with no test
framework, because `StationProtocol` deliberately has no Minecraft dependencies. It runs in every
`gradlew build`.

The ceiling: yt-dlp follows redirects, so an open redirect on an allowed site could still send it
somewhere else. The list narrows what a host can reach to a handful of large sites, not to links
that are harmless by construction.

## Testing

Run the dev client with `gradlew runClient`, then:

- `/jamcraft play <url>` - expect a "Streaming: title" message and audio 2 to 3 seconds later.
- `/jamcraft search <words>`, then click a result or run `/jamcraft play <number>`.
- `/jamcraft volume 50`, `/jamcraft pause`.
- `/jamcraft skip` mid-song, with a second song queued: the next one starts.
- `/jamcraft skip` **within the first two seconds** of `/jamcraft play <url>`. The log should
  show `Dropping a song that was skipped while it was still starting.` and then stay quiet. This
  is the case the `generation` guard exists for, and the only way to see it fire.
- `/jamcraft skip` with nothing playing: expect "There is nothing playing to skip!".
- `/jamcraft` on its own opens the radio screen, with a progress bar filling behind the title.
- Drag Minecraft's own Master Volume slider while a song plays: the music should follow it live.
- Walk through a nether portal mid-song: the music should carry on, a few seconds further in.
- Through a proxy, switch backend servers mid-song (`/server <name>`): the same, with or without a
  station. Then leave to the menu and join any server: local music carries on where it stopped, a
  listener is put back in their station, and a host's station has kept playing for its listeners.
- `Esc > Options > Music & Sounds`: the JamCraft slider sits under Narrator/Voice and UI, above
  the device selector, at the full row width.
- `/jamcraft config chat`, then `/jamcraft`: a text readout instead of the screen, and the status
  messages come back. `/jamcraft config gui` puts it back.

yt-dlp and ffmpeg errors go to the game log, which is the only place failures show up, as
`[yt-dlp] ...` / `[ffmpeg] ...` warnings. `Tools.logErrors` reads each tool's stderr itself and
never uses `Redirect.INHERIT`: under the CurseForge launcher the game's own stderr is a pipe nobody
reads once the game is up, and yt-dlp died on its first write to it ("Buffered 0 KiB ... in ~800
ms", then "the stream produced no audio"). Whether it happened changed from launch to launch, so
it looked tied to whatever was being tested at the time, stations included. The bundled yt-dlp reports 2026.08.19; it is worth replacing with a current build before blaming this
code for a stream that will not start.

### Not yet confirmed in game

Nothing in this document has been exercised in a running client. The ffmpeg decode command and
the yt-dlp search command were both verified from the command line, and everything compiles, but
in-game playback, click-to-play on search results, and the pause behaviour described above are
reasoned from the code and from Minecraft's sound classes rather than observed.
