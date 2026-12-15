package com.retrotechie.resources;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import com.retrotechie.MusicJam.MainJam;
import com.retrotechie.MusicJam.Song;
import com.retrotechie.MusicJam.Station.StationClient;
import com.retrotechie.MusicJam.Station.StationProtocol;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Turns a link into a queued song. Nothing is ever written to disk, see LiveAudioStream.
 */
public class SongRuntime {

	//The lookup costs a second yt-dlp call, so it runs off the client thread. A search result
	//already knows its title and length, and goes straight to streamSong(Song).
	public static void streamSong(String URL) {
		Thread lookup = new Thread(() -> streamSong(describe(URL)), "JamCraft-title-lookup");

		lookup.setDaemon(true);
		lookup.start();
	}

	public static void streamSong(String URL, String title) {
		streamSong(new Song(URL, title));
	}

	/**
	 * Plays a song, or hands it to the station when in one.
	 *
	 * <p>Returns false when nothing was started, so a screen can stay open instead of closing on
	 * an action that was refused.
	 */
	public static boolean streamSong(Song song) {
		//In a station the shared queue is the only queue, so the link goes to the host instead of
		//being played here, and comes back to everyone as a state broadcast.
		if(StationClient.isActive()) {
			//Checked here as well as on the host so a listener gets an immediate and specific
			//answer rather than a generic refusal after a round trip. The host checks again, and
			//that is the check that actually decides.
			if(!StationClient.role().canQueue()) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
						+ "You are a listener on " + StationClient.hostName() + "'s station, so you cannot add music."
						+ " Ask them to make you a moderator."));
				return false;
			}

			StationProtocol.Message queued = StationProtocol.Message.of("queue");
			queued.url = song.getSongUrl();
			queued.title = song.getSongTitle();
			queued.duration = song.getDuration();
			StationClient.send(queued);
			return true;
		}

		MessageHelper.sendChatMessage(Component.literal(ChatFormatting.DARK_AQUA + "♫ Streaming: " + song.getSongTitle() + " ♫"));
		Minecraft.getInstance().execute(() -> SongManager.PlaySong(song));
		return true;
	}

	/**
	 * Asks yt-dlp what the video is called and how long it runs, in one call.
	 *
	 * <p>Falls back to the raw link as the title and an unknown length, which is enough to play:
	 * a missing title only costs a tidy chat message, and a missing length only costs the progress
	 * bar on the radio screen.
	 */
	public static Song describe(String URL) {
		if(MainJam.pathToYTDLP == null) {
			return new Song(URL, URL);
		}

		//One line, tab separated, so a title containing anything at all stays unambiguous.
		ProcessBuilder pb = new ProcessBuilder(MainJam.pathToYTDLP,
				"--print", "%(title)s\t%(duration)s",
				"--no-warnings",
				//End of options, so a link can never be parsed as one. See LiveAudioStream.
				"--",
				URL);

		String line = "";

		try {
			Process process = pb.start();

			//Warnings go to the log, not into the title. stdout has to stay clean to be parsed.
			Tools.logErrors(process, "yt-dlp");

			//UTF-8 explicitly: titles are full of characters the platform default mangles.
			try (BufferedReader reader = new BufferedReader(
					new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
				String first = reader.readLine();

				if(first != null) {
					line = first;
				}

				//Drain the rest, or yt-dlp can block writing while this waits for it to exit.
				while(reader.readLine() != null) {
					//Discarded on purpose, only the first line is the template above.
				}
			}

			process.waitFor();
		} catch (IOException e) {
			MainJam.LOGGER.warn("Could not look up {}", URL, e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}

		int split = line.indexOf('\t');
		String title = split < 0 ? line.trim() : line.substring(0, split).trim();
		int duration = split < 0 ? 0 : parseDuration(line.substring(split + 1).trim());

		return new Song(URL, title.isEmpty() ? URL : title, duration);
	}

	//yt-dlp prints "NA" for anything with no length, a live stream most of all.
	public static int parseDuration(String text) {
		if(!text.matches("[0-9]{1,7}")) {
			return 0;
		}

		return Integer.parseInt(text);
	}
}
