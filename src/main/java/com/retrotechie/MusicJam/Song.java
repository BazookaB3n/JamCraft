package com.retrotechie.MusicJam;

/**
 * A song waiting in the queue: where to stream it from, what to call it, and how long it runs.
 */
public class Song {

	private final String songUrl;
	private final String songTitle;

	//Seconds, or 0 when yt-dlp could not say. Live streams genuinely have no length, so the radio
	//screen treats 0 as "no progress bar" rather than as an error.
	private final int duration;

	public Song(String songUrl, String songTitle) {
		this(songUrl, songTitle, 0);
	}

	public Song(String songUrl, String songTitle, int duration) {
		this.songUrl = songUrl;
		this.songTitle = songTitle;
		this.duration = Math.max(0, duration);
	}

	public String getSongUrl() {
		return songUrl;
	}

	public String getSongTitle() {
		return songTitle;
	}

	/** Length in seconds, or 0 when it is unknown. */
	public int getDuration() {
		return duration;
	}
}
