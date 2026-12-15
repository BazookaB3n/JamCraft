package com.retrotechie.resources;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import javax.sound.sampled.AudioFormat;

import com.retrotechie.MusicJam.MainJam;
import com.retrotechie.MusicJam.Station.StationProtocol;

import net.minecraft.client.sounds.AudioStream;

/**
 * Plays audio straight off the internet instead of downloading it to disk.
 *
 * The two tools are deliberately NOT piped into each other. yt-dlp writes compressed audio as
 * fast as the network allows into a memory buffer, and a second thread feeds that buffer into
 * ffmpeg, which decodes it to raw PCM for the sound engine. The reason is that yt-dlp must never
 * be made to wait: when it is throttled down to playback speed its connection sits idle and
 * YouTube eventually drops it ("Got error: N bytes read, M more expected"). Buffering the
 * compressed stream is cheap - a few MiB for a whole song, against roughly 12 MB per minute for
 * the same audio as PCM - so the download finishes in seconds and playback, pausing and seeking
 * afterwards never touch the network again.
 *
 * Minecraft closes this stream when it releases the channel, which kills both processes.
 */
public class LiveAudioStream implements AudioStream {

	//Raw PCM as produced by the ffmpeg command below.
	private static final int SAMPLE_RATE = 48000;
	private static final int CHANNELS = 2;
	private static final int FRAME_SIZE = CHANNELS * 2;
	private static final int BYTES_PER_SECOND = SAMPLE_RATE * FRAME_SIZE;
	private static final AudioFormat FORMAT = new AudioFormat(SAMPLE_RATE, 16, CHANNELS, true, false);

	private static final int CHUNK = 8192;				//stays a multiple of FRAME_SIZE
	private static final int QUEUE_CHUNKS = 128;		//~5 seconds of decoded audio held in memory
	private static final int PREBUFFER_CHUNKS = 48;		//~2 seconds before playback starts
	private static final long PREBUFFER_TIMEOUT_MS = 30000L;
	private static final int SILENCE_BYTES = (SAMPLE_RATE / 10) * FRAME_SIZE;	//100ms

	private static final int FETCH_CHUNK = 64 * 1024;
	//Only a backstop against something absurdly long, ~64 MiB of compressed audio.
	private static final int COMPRESSED_CHUNKS = 1024;

	private final Process fetch;
	private final Process decode;
	private final List<Thread> workers = new ArrayList<>(3);

	//Compressed audio waiting to be decoded, and decoded PCM waiting to be played.
	private final BlockingQueue<byte[]> compressed = new ArrayBlockingQueue<>(COMPRESSED_CHUNKS);
	private final BlockingQueue<byte[]> ready = new ArrayBlockingQueue<>(QUEUE_CHUNKS);

	//Set once yt-dlp has been read to the end, and once ffmpeg's output has been read to the end.
	private volatile boolean fetched = false;
	private volatile boolean drained = false;

	//Set once read() has told Minecraft the song is over. This is what tells a song that finished
	//apart from one whose channel was taken away, see SongManager.tick(). close() never sets it.
	private volatile boolean ended = false;

	//Partially consumed chunk, only touched by the sound engine thread.
	private byte[] chunk = null;
	private int chunkPos = 0;

	//Real audio handed over so far, which is what the radio screen's progress bar is drawn from.
	//Written by the sound engine thread, read by the client thread.
	private final AtomicLong playedBytes = new AtomicLong();

	//Where this stream was told to begin, so the position stays true for a late station joiner.
	private final int startSeconds;

	public LiveAudioStream(String url) throws IOException {
		this(url, 0);
	}

	/**
	 * @param startSeconds how far into the song to begin, for tuning in to a radio station
	 *                     part way through a song. 0 starts at the beginning.
	 */
	public LiveAudioStream(String url, int startSeconds) throws IOException {
		if(MainJam.pathToYTDLP == null || MainJam.pathToFFMPEG == null) {
			throw new IOException("yt-dlp/ffmpeg were not extracted, cannot stream");
		}

		//Every url the mod plays passes through here, whoever it came from, so this is the one
		//place the check cannot be forgotten. A radio station link arrives from another player and
		//becomes an argument to yt-dlp, which has options that run programs (--exec), so anything
		//that is not plainly an http(s) url is refused outright.
		if(!StationProtocol.isSafeUrl(url)) {
			throw new IOException("refusing to stream something that is not an http(s) link");
		}

		this.startSeconds = Math.max(0, startSeconds);

		ProcessBuilder grabber = new ProcessBuilder(MainJam.pathToYTDLP,
				"-f", "bestaudio",
				"--no-warnings",
				//Its stderr goes to the game log now (see below), so drop the progress bar and the
				//"Extracting URL" chatter. Errors are still printed in quiet mode.
				"--quiet",
				"-o", "-",
				//End of options: everything after is positional, so even a url that slipped past
				//the check above cannot be read as an option. Verified against the bundled yt-dlp:
				//without this "--version" is executed, with it it is treated as a url.
				"--",
				url);

		List<String> decoderArgs = new ArrayList<>(List.of(MainJam.pathToFFMPEG,
				"-hide_banner",
				"-loglevel", "error",
				"-i", "pipe:0"));

		if(this.startSeconds > 0) {
			//After -i on purpose. A pipe cannot be seeked, so ffmpeg decodes and throws away
			//everything up to the offset, which is accurate and still far faster than realtime.
			//yt-dlp still downloads from the start, but that finishes in seconds anyway.
			decoderArgs.add("-ss");
			decoderArgs.add(String.valueOf(this.startSeconds));
		}

		decoderArgs.addAll(List.of(
				"-vn",
				"-f", "s16le",
				"-ar", String.valueOf(SAMPLE_RATE),
				"-ac", String.valueOf(CHANNELS),
				"pipe:1"));

		ProcessBuilder decoder = new ProcessBuilder(decoderArgs);

		fetch = grabber.start();
		decode = decoder.start();

		//Send both tools' complaints to the game log, they are the only clue when a URL fails.
		//Read by us rather than inherited, see Tools.logErrors for why that matters.
		Tools.logErrors(fetch, "yt-dlp");
		Tools.logErrors(decode, "ffmpeg");

		start("JamCraft-audio-fetch", this::fetchLoop);
		start("JamCraft-audio-decode", this::feedLoop);
		start("JamCraft-audio-feed", this::pumpLoop);
	}

	private void start(String name, Runnable body) {
		Thread thread = new Thread(body, name);
		thread.setDaemon(true);
		workers.add(thread);
		thread.start();
	}

	//Drains yt-dlp at full speed. This is the thread that must never be made to wait.
	private void fetchLoop() {
		long startedAt = System.currentTimeMillis();
		long total = 0;

		try (InputStream in = fetch.getInputStream()) {
			byte[] buffer = new byte[FETCH_CHUNK];
			int read;

			while((read = in.read(buffer)) > 0) {
				compressed.put(Arrays.copyOf(buffer, read));
				total += read;
			}
		} catch (IOException e) {
			MainJam.LOGGER.error("Downloading the audio stream failed", e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} finally {
			fetched = true;
			MainJam.LOGGER.info("Buffered {} KiB of compressed audio in {} ms",
					total / 1024L, System.currentTimeMillis() - startedAt);
		}
	}

	//Hands the buffered audio to ffmpeg. Blocking here is harmless, nothing local times out.
	private void feedLoop() {
		try (OutputStream out = decode.getOutputStream()) {
			while(true) {
				byte[] next = compressed.poll(100L, TimeUnit.MILLISECONDS);

				if(next == null) {
					//Nothing buffered: finished only once yt-dlp is done as well.
					if(fetched && compressed.isEmpty()) {
						break;
					}

					continue;
				}

				out.write(next);
			}
		} catch (IOException e) {
			//ffmpeg going away first is normal when a song is skipped.
			MainJam.LOGGER.debug("Stopped feeding ffmpeg", e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	//Reads ffmpeg's PCM into the queue Minecraft pulls from.
	private void pumpLoop() {
		byte[] buffer = new byte[CHUNK];
		int carry = 0;

		try (InputStream in = decode.getInputStream()) {
			while(true) {
				int read = in.read(buffer, carry, buffer.length - carry);
				if(read < 0) {
					break;
				}

				//Only hand over whole frames, a half frame would desync the channels.
				int available = carry + read;
				int aligned = available - (available % FRAME_SIZE);
				carry = available - aligned;

				if(aligned > 0) {
					ready.put(Arrays.copyOf(buffer, aligned));
					if(carry > 0) {
						System.arraycopy(buffer, aligned, buffer, 0, carry);
					}
				}
			}
		} catch (IOException e) {
			MainJam.LOGGER.error("Live audio stream ended early", e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} finally {
			drained = true;
		}
	}

	//Call this off the client thread before playback, so the first seconds do not stutter.
	public void awaitPrebuffer() {
		long deadline = System.currentTimeMillis() + PREBUFFER_TIMEOUT_MS;

		while(!drained && ready.size() < PREBUFFER_CHUNKS && System.currentTimeMillis() < deadline) {
			try {
				Thread.sleep(50L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	public boolean hasAudio() {
		return !ready.isEmpty() || !drained;
	}

	/** True once the last of the song has been handed to the sound engine. */
	public boolean ended() {
		return ended;
	}

	/**
	 * Seconds of the song handed to the sound engine so far.
	 *
	 * <p>This runs slightly ahead of what the player can hear: OpenAL holds up to four seconds of
	 * decoded audio (four one second buffers), and this counts audio as it goes into that queue
	 * rather than as it comes out. Fine for a progress bar, not accurate enough to seek with.
	 */
	public double playedSeconds() {
		//Offset included, so a listener who tuned in half way through shows the real position in
		//the song rather than however long they personally have been listening.
		return startSeconds + playedBytes.get() / (double) BYTES_PER_SECOND;
	}

	@Override
	public AudioFormat getFormat() {
		return FORMAT;
	}

	@Override
	public ByteBuffer read(int size) {
		int wanted = size - (size % FRAME_SIZE);
		ByteBuffer out = ByteBuffer.allocateDirect(wanted).order(ByteOrder.nativeOrder());

		while(out.hasRemaining()) {
			if(chunk == null || chunkPos >= chunk.length) {
				chunk = ready.poll();
				chunkPos = 0;

				if(chunk == null) {
					break;
				}
			}

			int copied = Math.min(out.remaining(), chunk.length - chunkPos);
			out.put(chunk, chunkPos, copied);
			chunkPos += copied;
		}

		if(out.position() > 0) {
			//Only real audio counts towards the position. The starvation silence below does not,
			//because it delays the song rather than advancing through it.
			playedBytes.addAndGet(out.position());
			return out.flip();
		}

		//An empty buffer tells Minecraft the song is over, so only send one at the real end.
		if(drained) {
			ended = true;
			return out.flip();
		}

		//Starved: a little silence keeps the channel alive while the pipeline catches up.
		return ByteBuffer.allocateDirect(Math.min(wanted, SILENCE_BYTES)).order(ByteOrder.nativeOrder());
	}

	@Override
	public void close() {
		//Killing the processes is what unblocks any thread sitting in a read or a write.
		decode.destroy();
		fetch.destroy();

		for(Thread worker : workers) {
			worker.interrupt();
		}

		compressed.clear();
		ready.clear();
	}
}
