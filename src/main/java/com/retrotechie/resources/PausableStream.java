package com.retrotechie.resources;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import javax.sound.sampled.AudioFormat;

import net.minecraft.client.sounds.AudioStream;

/**
 * Wraps a song so JamCraft can pause it without using the sound channel's own pause.
 *
 * Channel.pause() cannot be used from a chat command: as soon as the chat screen closes,
 * Gui hands control back to the game and calls SoundManager.resume(), which unpauses every
 * channel the sound engine owns, ours included. Pausing therefore has to happen on our side
 * of the stream - while paused this hands Minecraft silence and leaves the real audio
 * untouched, so the song carries on from the same spot when it is resumed.
 */
public class PausableStream implements AudioStream {

	//How much silence to hand over at a time while paused. Small, so resuming is prompt.
	private static final int SILENCE_MILLIS = 100;

	private final AudioStream song;
	private final int frameSize;
	private final int silenceBytes;

	private volatile boolean paused = false;

	public PausableStream(AudioStream song) {
		this.song = song;

		AudioFormat format = song.getFormat();
		this.frameSize = Math.max(1, format.getFrameSize());

		int bytes = (int) (format.getFrameRate() / (1000.0F / SILENCE_MILLIS)) * frameSize;
		this.silenceBytes = Math.max(frameSize, bytes - (bytes % frameSize));
	}

	public void setPaused(boolean paused) {
		this.paused = paused;
	}

	public boolean isPaused() {
		return paused;
	}
	
	@Override
	public AudioFormat getFormat() {
		return song.getFormat();
	}

	@Override
	public ByteBuffer read(int size) throws IOException {
		if(paused) {
			//Never an empty buffer: that would tell Minecraft the song had ended.
			int wanted = Math.min(size, silenceBytes);
			wanted = Math.max(frameSize, wanted - (wanted % frameSize));
			return ByteBuffer.allocateDirect(wanted).order(ByteOrder.nativeOrder());
		}

		return song.read(size);
	}

	@Override
	public void close() {
		//Deliberately leaves the song running. The sound engine closes this whenever it takes the
		//channel away, which is not always the end of the song: SongManager.tick() hands the same
		//song to a new channel, and SongManager.releaseChannel() closes it once it really is done.
	}
}
