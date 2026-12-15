package com.retrotechie.resources;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.mojang.blaze3d.audio.Library;

import com.retrotechie.MusicJam.MainJam;
import com.retrotechie.MusicJam.Song;
import com.retrotechie.MusicJam.Station.StationClient;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundSource;

public class SongManager {

	//If the song is paused or not
    public static boolean paused = false;
    //If the queue is being shuffled.
    public static boolean shuffle = false;

    //The queue and the active channel are only ever touched from the client thread.
    private static final List<Song> queue = new ArrayList<>();
    private static final Random random = new Random();

    //Channels are handed out and driven on the sound engine thread, these report back from it.
    private static final AtomicBoolean started = new AtomicBoolean();
    private static final AtomicBoolean finished = new AtomicBoolean();
    //Minecraft sound playblack system access. 
    private static ChannelAccess.ChannelHandle channelHandle;

    //The mod's own level, 0 to 1. The gain actually sent to the channel is this scaled by
    //Minecraft's master slider, see effectiveVolume().
    private static float volume = 1.0F;

    //Last master level pushed to the channel, so tick() can notice the player moving that slider.
    private static float lastMaster = -1.0F;

    //The song attached to the active channel, which is what pausing acts on.
    private static volatile PausableStream playing;

    //The same stream before it was wrapped, which is what knows how far through the song it is.
    private static volatile LiveAudioStream liveStream;

    //True between asking for a song and it actually playing, so nothing starts a second channel.
    private static boolean pending = false;

    //The song the mod is currently playing or starting, for the radio screen to display.
    private static Song current;

    //Seconds after which playback stops itself, for previewing a search result. 0 is a normal
    //play with no limit.
    private static int sampleSeconds = 0;

    //Bumped every time the mod moves on to a different song. Starting one takes a couple of
    //seconds of asynchronous work, and a skip in the middle of that has to be able to throw the
    //result away instead of letting it play. Client thread only, like everything else here.
    private static int generation = 0;

    //Where the latest openLive() was asked to begin, so a song still starting knows its position.
    private static int openedFrom = 0;

    //When the station song in current went on air, see playNow(). Unused for a local song.
    private static long currentAiredAt = 0L;

    //True from leaving a server until reaching the next one, see hold(). Nothing plays meanwhile,
    //and current is kept to carry on with, heldAt seconds in.
    private static boolean held = false;
    private static int heldAt = 0;

    //YouTube turns a download away now and then ("HTTP Error 403: Forbidden" from yt-dlp) and the
    //same link plays fine a few seconds later, so a song that fails to start is tried again before
    //it is given up on. Each attempt is a fresh yt-dlp, which asks for a fresh download link.
    private static final int STREAM_ATTEMPTS = 3;
    private static final long RETRY_DELAY_SECONDS = 3L;

    //Opening a live stream spawns processes and buffers a couple of seconds, so never on a game thread.
    private static final ExecutorService OPENER = Executors.newSingleThreadExecutor(job -> {
    	Thread thread = new Thread(job, "JamCraft-stream-open");
    	thread.setDaemon(true);
    	return thread;
    });

	//Adds a song to the song queue, and starts it when nothing is playing yet.
	public static void PlaySong(Song song) {
		MainJam.LOGGER.info("{} added to queue.", song.getSongTitle());
		queue.add(song);

		if(channelHandle == null && !pending) {
			playNext();
		}
	}

	//Minecraft only refills the channel's buffers, so the mod has to notice when a song ran out.
	public static void tick() {
		if(held) {
			timeOutHeldStationSong();
			return;
		}

		if(channelHandle == null) {
			return;
		}

		if(channelHandle.isStopped() || finished.get()) {
			LiveAudioStream live = liveStream;

			//Taken away rather than finished. The sound engine stops every channel, ours included,
			//whenever the level changes - a proxy moving the player to another server does it twice,
			//a dimension change once - and on F3+T or a new audio device. The stream is still running
			//(see PausableStream.close()), so it goes straight onto a new channel and only the few
			//seconds OpenAL was holding are lost. started is false only when attach() itself failed,
			//which is not worth another go.
			if(started.get() && live != null && !live.ended()) {
				channelHandle = null;
				playing = null;
				started.set(false);
				pending = true;
				acquireChannel(live, generation);
				return;
			}

			songFinished();
			return;
		}

		//Minecraft's master slider is not wired to this channel by anything, because the channel
		//is not a registered SoundInstance. Watching it here is what makes dragging that slider
		//affect the music straight away instead of only on the next song.
		float master = masterVolume();
		if(master != lastMaster) {
			lastMaster = master;
			applyVolume();
		}

		//A sample is a short listen, not a song: stop it once enough has been heard. Done here
		//rather than on a timer so it measures audio actually played, not wall clock time spent
		//buffering.
		if(sampleSeconds > 0 && elapsed() >= sampleSeconds) {
			stopAll();
			//A station's own song was interrupted to play this, so ask for it back.
			StationClient.resync();
			return;
		}

		if(started.get() && !paused) {
			channelHandle.execute(channel -> {
				if(channel.stopped()) {
					finished.set(true);
				}
			});
		} else if(paused) {
			//Minecraft unpauses every channel it owns each time a screen closes, so hold ours
			//down. It is muted meanwhile, so the moment it slips through is not audible.
			channelHandle.execute(channel -> channel.pause());
		}
	}

	/**
	 * Stops playback for the player leaving a server, keeping the song, where it had got to and
	 * the queue, so {@link #carryOn()} can pick it up on the next one.
	 *
	 * <p>The channel would be lost regardless: disconnecting stops every sound. A pause is kept
	 * as it was.
	 */
	public static void hold() {
		if(held) {
			return;
		}

		//A song still opening has no stream to ask yet, so it goes by where it was opened from.
		heldAt = liveStream != null ? Math.max(0, elapsed()) : openedFrom;
		releaseChannel();
		generation++;
		pending = false;
		held = true;
	}

	/** Undoes {@link #hold()} on reaching a server. */
	public static void carryOn() {
		if(!held) {
			return;
		}

		held = false;

		//A station went on without us, so it is asked for its song again, which rejoins wherever
		//the station has got to.
		if(StationClient.resync() || current == null) {
			return;
		}

		//Seeking to the very end gives no audio, which would look like a broken link. elapsed() runs
		//a few seconds ahead of what was heard anyway, so call it finished.
		if(current.getDuration() > 0 && heldAt >= current.getDuration() - 2) {
			playNext();
			return;
		}

		pending = true;
		openLive(current, generation, heldAt, 0L, 1);
	}

	/**
	 * While held, a station still carries on for its other listeners. When this player owns it,
	 * nobody else can say its song is over (see {@link StationClient#handleSongEnded()}), so the
	 * song is timed out by its length here rather than stalling the station until they are back.
	 * A song with no known length, such as a live stream, does wait for them.
	 */
	private static void timeOutHeldStationSong() {
		Song song = current;

		if(song != null && song.getDuration() > 0 && StationClient.isActive()
				&& System.currentTimeMillis() - currentAiredAt >= song.getDuration() * 1000L) {
			songFinished();
		}
	}

	private static void playNext() {
		releaseChannel();
		//Whatever was still being opened for the previous song is now stale.
		generation++;
		pending = false;
		paused = false;

		Song song = nextSong();
		//Also clears the radio screen's display when the queue has run dry.
		current = song;

		if(song == null) {
			return;
		}

		MainJam.LOGGER.info("Now streaming: {}", song.getSongTitle());
		pending = true;
		openLive(song, generation, 0, 0L, 1);
	}

	/**
	 * A song ran out, or the channel was taken away.
	 *
	 * <p>In a radio station the shared queue decides what comes next, so the local queue must not
	 * advance underneath it. {@link StationClient#handleSongEnded()} says which case this is.
	 */
	private static void songFinished() {
		if(StationClient.handleSongEnded()) {
			stopAll();
			return;
		}

		playNext();
	}

	/**
	 * Plays one song immediately, replacing anything queued locally.
	 *
	 * <p>This is how a radio station drives playback: the station is the queue, so the local one
	 * has no say. {@code startSeconds} is how far in to begin, for tuning in part way through.
	 */
	public static void playNow(Song song, int startSeconds) {
		releaseChannel();
		generation++;
		pending = false;
		paused = false;
		sampleSeconds = 0;
		queue.clear();

		current = song;
		//When the song went on air, so a retry can rejoin it where it has got to by then.
		currentAiredAt = System.currentTimeMillis() - startSeconds * 1000L;

		//Between servers a station's songs are only kept track of, see hold().
		if(held) {
			return;
		}

		pending = true;
		openLive(song, generation, startSeconds, currentAiredAt, 1);
	}

	/** Stops everything and forgets the queue, without moving on to anything else. */
	public static void stopAll() {
		releaseChannel();
		generation++;
		pending = false;
		paused = false;
		sampleSeconds = 0;
		queue.clear();
		current = null;
	}

	/**
	 * Plays the first few seconds of a song, to check it is the right one before committing.
	 *
	 * <p>Deliberately local: a sample never touches a radio station's queue, and when it finishes
	 * the station's own song is asked for again.
	 */
	public static void playSample(Song song, int seconds) {
		playNow(song, 0);
		sampleSeconds = Math.max(1, seconds);
	}

	/** True while a preview is playing, so a screen can label the button accordingly. */
	public static boolean isSampling() {
		return sampleSeconds > 0;
	}

	//Starts yt-dlp/ffmpeg and waits for a couple of seconds of audio before asking for a channel.
	//airedAt is when a station's song went on air, or 0 for a song that waits for us. attempt
	//counts from 1, see STREAM_ATTEMPTS.
	private static void openLive(Song song, int gen, int startSeconds, long airedAt, int attempt) {
		openedFrom = startSeconds;

		OPENER.submit(() -> {
			try {
				LiveAudioStream live = new LiveAudioStream(song.getSongUrl(), startSeconds);
				live.awaitPrebuffer();

				if(!live.hasAudio()) {
					live.close();
					throw new IOException("the stream produced no audio");
				}

				Minecraft.getInstance().execute(() -> acquireChannel(live, gen));
			} catch (IOException e) {
				//Skipped songs are allowed to fail quietly, and must not advance the queue twice.
				Minecraft.getInstance().execute(() -> {
					if(gen != generation) {
						return;
					}

					if(attempt < STREAM_ATTEMPTS) {
						MainJam.LOGGER.warn("Could not stream {} ({}), trying again in {} seconds (attempt {} of {})",
								song.getSongTitle(), e.getMessage(), RETRY_DELAY_SECONDS, attempt, STREAM_ATTEMPTS);
						retryLater(song, gen, startSeconds, airedAt, attempt + 1);
						return;
					}

					MainJam.LOGGER.error("Could not stream {}", song.getSongTitle(), e);
					//Always shown: a failure has nowhere else to surface, in either mode.
					MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Could not stream that link after "
							+ STREAM_ATTEMPTS + " tries! Check the game log for the yt-dlp/ffmpeg output."));
					playNext();
				});
			}
		});
	}

	/**
	 * Has another go at a song that failed to start, after a short pause. Client thread.
	 *
	 * <p>pending stays set throughout, so the radio screen keeps saying the song is starting and a
	 * skip still works: it bumps generation, which is what calls the retry off.
	 */
	private static void retryLater(Song song, int gen, int startSeconds, long airedAt, int attempt) {
		MessageHelper.sendChatMessage(Component.literal(ChatFormatting.GOLD + "That stream did not start, trying again..."));

		CompletableFuture.delayedExecutor(RETRY_DELAY_SECONDS, TimeUnit.SECONDS, Minecraft.getInstance()).execute(() -> {
			if(gen != generation) {
				return;
			}

			int from = startSeconds;

			//A station's song carried on for everyone else while this one waited, so rejoin it where
			//it has got to. A queued song waits for us, and a sample is a preview from the top
			//(tick() measures it from 0), so both start where they were asked to.
			if(airedAt > 0 && sampleSeconds == 0) {
				from = (int) ((System.currentTimeMillis() - airedAt) / 1000L);
			}

			openLive(song, gen, from, airedAt, attempt);
		});
	}

	//A skip while a song was still opening leaves its stream with nowhere to go.
	private static boolean stale(int gen, AudioStream audio) {
		if(gen == generation) {
			return false;
		}

		MainJam.LOGGER.info("Dropping a song that was skipped while it was still starting.");
		closeQuietly(audio);
		return true;
	}

	//Minecraft mixes the mod's audio itself, but it will not hand out a channel right away.
	private static void acquireChannel(LiveAudioStream audio, int gen) {
		if(stale(gen, audio)) {
			return;
		}

		SoundEngine soundEngine = Minecraft.getInstance().getSoundManager().soundEngine;
		soundEngine.channelAccess.createHandle(Library.Pool.STREAMING)
				.thenAccept(handle -> Minecraft.getInstance().execute(() -> attach(handle, audio, gen)));
	}

	private static void attach(ChannelAccess.ChannelHandle handle, LiveAudioStream audio, int gen) {
		//Skipped after the channel was asked for: hand the channel straight back.
		if(stale(gen, audio)) {
			if(handle != null) {
				handle.execute(channel -> channel.stop());
			}

			return;
		}

		if(handle == null) {
			MainJam.LOGGER.error("Could not access a streaming sound channel!");
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Minecraft would not give JamCraft a sound channel!"));
			pending = false;
			//Nothing will play it, so do not leave the stream (or its processes) running.
			closeQuietly(audio);
			return;
		}

		channelHandle = handle;
		pending = false;
		started.set(false);
		finished.set(false);

		//Wrapped so pausing can be done on our side of the stream, see PausableStream. Set before
		//the channel is told to play, so a pause during start-up is not lost.
		PausableStream song = new PausableStream(audio);
		//A song picked up again after losing its channel starts the way it was left, see tick().
		//tick() then holds the channel itself paused.
		song.setPaused(paused);
		playing = song;
		liveStream = audio;

		float gain = paused ? 0.0F : effectiveVolume();
		lastMaster = masterVolume();

		handle.execute(channel -> {
			try {
				channel.setVolume(gain);
				//Music should not get quieter as the player walks around.
				channel.disableAttenuation();
				channel.setRelative(true);

				//The channel only borrows the song: releaseChannel() is what closes it.
				channel.attachBufferStream(song);
				channel.play();
				started.set(true);
			} catch (RuntimeException e) {
				MainJam.LOGGER.error("Error in loading song into the sound engine!", e);
				closeQuietly(audio);
				//Let the next tick move on to whatever else is queued.
				finished.set(true);
			}
		});
	}

	private static Song nextSong() {
		if(queue.isEmpty()) {
			return null;
		}

		return queue.remove(shuffle ? random.nextInt(queue.size()) : 0);
	}

	private static void releaseChannel() {
		ChannelAccess.ChannelHandle handle = channelHandle;
		LiveAudioStream live = liveStream;
		channelHandle = null;
		playing = null;
		liveStream = null;
		started.set(false);
		finished.set(false);

		if(handle != null) {
			//Do not call handle.release() here. That nulls the handle's channel straight away,
			//which both skips the stop() below and leaves a dead handle inside the sound
			//engine's private channel set, where its next tick NPEs on it. Stopping the channel
			//is enough: the engine releases and forgets any channel that reports stopped.
			handle.execute(channel -> channel.stop());
		}

		//The channel never closes the song, see PausableStream.close(), and may already be gone.
		//Closing while the sound thread is part way through a read is fine: that read comes back
		//short, and the channel is stopping anyway.
		closeQuietly(live);
	}

	private static void closeQuietly(AutoCloseable source) {
		if(source == null) {
			return;
		}

		try {
			source.close();
		} catch (Exception e) {
			MainJam.LOGGER.warn("Could not close the song file", e);
		}
	}

	//Pauses the song that is currently playing.
	public static void pauseSong() {
		PausableStream song = playing;
		if(song == null || paused) {
			return;
		}

		paused = true;
		//Future reads become silence, which is what survives Minecraft unpausing our channel
		//behind our back (Gui calls SoundManager.resume() whenever a screen closes).
		song.setPaused(true);

		ChannelAccess.ChannelHandle handle = channelHandle;
		if(handle != null) {
			handle.execute(channel -> {
				//Muting is what makes the pause instant: OpenAL is already holding up to four
				//seconds of decoded audio, and gain applies to that immediately, while silence
				//only affects what has not been handed over yet.
				channel.setVolume(0.0F);
				//Pausing as well keeps those seconds for the resume instead of draining them.
				channel.pause();
			});
		}
	}

	//Resumes the song if it is not currently playing.
	public static void resumeSong() {
		PausableStream song = playing;
		if(song == null || !paused) {
			return;
		}

		paused = false;
		song.setPaused(false);

		ChannelAccess.ChannelHandle handle = channelHandle;
		if(handle != null) {
			float gain = effectiveVolume();
			handle.execute(channel -> {
				channel.setVolume(gain);
				channel.unpause();
			});
		}
	}

	public static void setVolume(int Volume){
		volume = Math.max(0.0F, Math.min(1.0F, Volume / 100.0F));
		//Mirrored into the config so it survives a restart. Writing the file is left to whoever
		//changed the setting, so dragging a slider does not write to disk every frame.
		JamConfig.get().volume = Math.round(volume * 100.0F);

		applyVolume();
	}

	/**
	 * Minecraft's master slider scales the mod's audio the way it scales everything else, so 50%
	 * in JamCraft under a 10% master comes out at an effective 5%.
	 *
	 * <p>Nothing does this for us: the channel is not a registered SoundInstance, so the sound
	 * engine never applies a category volume to it.
	 */
	private static float effectiveVolume() {
		return volume * masterVolume();
	}

	private static float masterVolume() {
		Options options = Minecraft.getInstance().options;

		//Null only while the game is still being constructed, which is when the config is loaded.
		return options == null ? 1.0F : options.getSoundSourceVolume(SoundSource.MASTER);
	}

	//Pushes the current level at the channel, unless it is muted for a pause on purpose.
	private static void applyVolume() {
		if(channelHandle == null || paused) {
			return;
		}

		float gain = effectiveVolume();
		channelHandle.execute(channel -> channel.setVolume(gain));
	}

	/** The mod's own volume as a percentage, ignoring the master slider. */
	public static int getVolume() {
		return Math.round(volume * 100.0F);
	}

	/** The song being played or started, or null when nothing is. */
	public static Song current() {
		return current;
	}

	/** How many songs are waiting behind the current one. */
	public static int queued() {
		return queue.size();
	}

	/** True while a song is still spawning processes and buffering, before any audio comes out. */
	public static boolean isStarting() {
		return pending;
	}

	/** True once a channel is open, whether it is paused or not. */
	public static boolean hasChannel() {
		return channelHandle != null;
	}

	/** Seconds of the current song played so far, or -1 when nothing is playing. */
	public static int elapsed() {
		LiveAudioStream stream = liveStream;
		return stream == null ? -1 : (int) stream.playedSeconds();
	}

	/**
	 * How far through the current song, 0 to 1, or -1 when there is no way to tell: nothing
	 * playing, or a live stream with no length for the fraction to be measured against.
	 */
	public static float progress() {
		LiveAudioStream stream = liveStream;
		Song song = current;

		if(stream == null || song == null || song.getDuration() <= 0) {
			return -1.0F;
		}

		float done = (float) (stream.playedSeconds() / song.getDuration());
		return Math.max(0.0F, Math.min(1.0F, done));
	}

	/**
	 * Stops whatever is playing, or still starting up, and moves to the next queued song.
	 * Returns false when there was nothing to skip.
	 */
	public static boolean skipSong() {
		//pending covers the couple of seconds before a song is audible, so a stream that is slow
		//or stuck can still be abandoned. playNext() invalidates it, see generation.
		if(channelHandle == null && !pending) {
			return false;
		}

		playNext();
		return true;
	}
}
