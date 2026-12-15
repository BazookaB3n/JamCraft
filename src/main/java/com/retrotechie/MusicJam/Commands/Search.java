package com.retrotechie.MusicJam.Commands;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import com.retrotechie.MusicJam.MainJam;
import com.retrotechie.MusicJam.Screens.SearchScreen;
import com.retrotechie.MusicJam.Song;
import com.retrotechie.MusicJam.Utilities.Command;
import com.retrotechie.MusicJam.Utilities.CommandRegistry;
import com.retrotechie.resources.JamConfig;
import com.retrotechie.resources.MessageHelper;
import com.retrotechie.resources.SongRuntime;
import com.retrotechie.resources.Tools;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;

public class Search {

	private static final ExecutorService executor = Executors.newSingleThreadExecutor(job -> {
		Thread thread = new Thread(job, "JamCraft-search");
		thread.setDaemon(true);
		return thread;
	});

	public static final int DEFAULT_RESULTS = 10;
	public static final int MAX_RESULTS = 25;

	//Results of the most recent search, so "/jamcraft play 3" can pick one.
	private static volatile List<Song> lastResults = List.of();

	public static void register(CommandRegistry registry) {
		Command Search = new Command("search", "Finds videos to play. With no words, opens the search screen.", (args) -> {
			String query = args.length == 0 ? "" : String.join(" ", args);

			//In GUI mode the screen is the search interface, pre-filled with anything typed.
			if(JamConfig.get().guiMode) {
				SearchScreen.request(query);
				return;
			}

			if(query.isBlank()) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Please enter something to search for!"));
				return;
			}

			MessageHelper.sendChatMessage(Component.literal(ChatFormatting.GRAY + "Searching for " + ChatFormatting.DARK_AQUA + query + ChatFormatting.GRAY + "..."));

			search(query, DEFAULT_RESULTS, results -> {
				if(results.isEmpty()) {
					MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "No results for " + query));
					return;
				}

				report(query, results);
			});
		});
		registry.register(Search);
	}

	/**
	 * Runs a search off the client thread.
	 *
	 * <p>The callback runs on the client thread with the results, which is what lets a screen
	 * update from it safely. An empty list means the search failed or found nothing; the reason
	 * is in the game log, because only the caller knows how it wants to report that.
	 */
	public static void search(String query, int limit, Consumer<List<Song>> onDone) {
		//execute() and not submit(): submit parks any exception in a Future nobody reads, which
		//makes a failed search look exactly like an empty one.
		executor.execute(() -> {
			List<Song> results = fetch(query, Math.max(1, Math.min(MAX_RESULTS, limit)));

			Minecraft.getInstance().execute(() -> {
				if(!results.isEmpty()) {
					lastResults = results;
				}

				onDone.accept(results);
			});
		});
	}

	//Lets "/jamcraft play 3" and "/jamcraft stream 3" pick a result from the last search.
	//Returns true when the argument was a result number, whether or not it could be played.
	public static boolean tryPlayResult(String arg) {
		//Capped at 9 digits so a silly number cannot overflow the parse.
		if(!arg.matches("[0-9]{1,9}")) {
			return false;
		}

		List<Song> results = lastResults;
		int index = Integer.parseInt(arg);

		if(results.isEmpty()) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Nothing has been searched yet! Try " + ChatFormatting.DARK_AQUA + "/jamcraft search <name>" + ChatFormatting.DARK_RED + " first."));
			return true;
		}

		if(index >= results.size()) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "There is no result #" + index + ". The last search found " + results.size() + "."));
			return true;
		}

		//Title and length are already known, so this streams with no extra lookup.
		SongRuntime.streamSong(results.get(index));
		return true;
	}

	//Blocking. Only ever called on the search executor.
	private static List<Song> fetch(String query, int limit) {
		List<Song> results = new ArrayList<>();

		if(MainJam.pathToYTDLP == null) {
			MainJam.LOGGER.error("Cannot search, yt-dlp was not extracted");
			return results;
		}

		//--print puts the id, length and title on one line, --flat-playlist stops yt-dlp from
		//fully extracting every hit just to list it. The title goes last because it is the one
		//field that could itself contain a tab.
		ProcessBuilder pb = new ProcessBuilder(MainJam.pathToYTDLP,
				"--flat-playlist",
				"--no-warnings",
				"--print", "%(id)s\t%(duration)s\t%(title)s",
				//End of options, with the search term after it. The "ytsearch" prefix already
				//means it cannot lead with a dash, but keeping the rule uniform across every
				//yt-dlp call removes the need to reason about it again. See LiveAudioStream.
				"--",
				"ytsearch" + limit + ":" + query);

		try {
			Process process = pb.start();

			//Errors go to the game log, stdout stays a pipe this code can actually read.
			Tools.logErrors(process, "yt-dlp");

			try (BufferedReader reader = new BufferedReader(
					new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {

				String line;
				while ((line = reader.readLine()) != null) {
					if(line.isBlank()) {
						continue;
					}

					Song song = parseResult(line);
					if(song != null) {
						results.add(song);
					}
				}
			}

			//Wait only once the pipe is drained, or yt-dlp blocks writing while this blocks on it.
			int exitCode = process.waitFor();
			if(exitCode != 0) {
				MainJam.LOGGER.warn("yt-dlp search exited with code {}", exitCode);
			}

			if(results.isEmpty()) {
				MainJam.LOGGER.warn("No results for \"{}\"", query);
			}
		} catch (IOException e) {
			MainJam.LOGGER.error("Search for \"{}\" failed", query, e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}

		return results;
	}

	//One line of the --print template above. Null when it is too mangled to use.
	private static Song parseResult(String line) {
		//Limit 3 so only the first two tabs split, leaving the title whole.
		String[] fields = line.split("\t", 3);

		if(fields.length < 1 || fields[0].isBlank()) {
			return null;
		}

		String id = fields[0].trim();
		int duration = fields.length < 2 ? 0 : SongRuntime.parseDuration(fields[1].trim());
		String title = fields.length < 3 || fields[2].isBlank() ? id : fields[2].trim();

		return new Song("https://www.youtube.com/watch?v=" + id, title, duration);
	}

	private static void report(String search, List<Song> results) {
		//Always shown, in both modes: there is no search screen in chat mode, so chat is the only
		//place these can appear, and a search that printed nothing would look broken.
		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "=== " + ChatFormatting.DARK_AQUA + "Results for " + search + ChatFormatting.GRAY + " ==="));

		for(int n = 0; n < results.size(); n++) {
			Song song = results.get(n);
			final int index = n;

			//Clicking runs the command for you, typing the number does the same thing.
			MessageHelper.sendAlways(Component
					.literal(ChatFormatting.DARK_AQUA + "[" + n + "] " + ChatFormatting.WHITE + song.getSongTitle() + length(song))
					.withStyle(style -> style.withClickEvent(new ClickEvent.RunCommand("/jamcraft play " + index))));
		}

		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "Click a result, or run " + ChatFormatting.DARK_AQUA + "/jamcraft play <number>"));
	}

	/** " (3:45)", or nothing at all when yt-dlp had no length for it. */
	public static String clock(int seconds) {
		if(seconds <= 0) {
			return "";
		}

		return String.format("%d:%02d", seconds / 60, seconds % 60);
	}

	private static String length(Song song) {
		String clock = clock(song.getDuration());
		return clock.isEmpty() ? "" : ChatFormatting.GRAY + " (" + clock + ")";
	}
}
