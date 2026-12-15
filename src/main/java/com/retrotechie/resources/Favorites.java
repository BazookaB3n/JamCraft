package com.retrotechie.resources;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.retrotechie.MusicJam.MainJam;
import com.retrotechie.MusicJam.Song;

import net.fabricmc.loader.api.FabricLoader;

/**
 * Songs the player kept, in <code>config/jamcraft-favorites.txt</code>.
 *
 * <p>A plain tab separated text file rather than JSON, so it can be edited, pasted between
 * machines or shared with a friend in a chat message without any tooling. One song per line:
 *
 * <pre>
 * https://www.youtube.com/watch?v=xxxxxxxxxxx    Some Song Title    225
 * </pre>
 *
 * <p>Read once on startup and kept in memory, because the list is small and the search screen
 * reads it every frame it is open.
 */
public class Favorites {

	private static final List<Song> saved = new ArrayList<>();
	private static boolean loaded = false;

	public static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve("jamcraft-favorites.txt");
	}

	/** Everything saved, newest last. The returned list is a copy and is safe to hold. */
	public static List<Song> all() {
		ensureLoaded();
		return List.copyOf(saved);
	}

	public static boolean contains(String url) {
		ensureLoaded();

		for(Song song : saved) {
			if(song.getSongUrl().equals(url)) {
				return true;
			}
		}

		return false;
	}

	/** Adds a song, or removes it if it was already there. Returns true when it is now saved. */
	public static boolean toggle(Song song) {
		ensureLoaded();

		if(contains(song.getSongUrl())) {
			saved.removeIf(entry -> entry.getSongUrl().equals(song.getSongUrl()));
			save();
			return false;
		}

		saved.add(song);
		save();
		return true;
	}

	private static void ensureLoaded() {
		if(loaded) {
			return;
		}

		loaded = true;
		Path file = path();

		if(!Files.isRegularFile(file)) {
			return;
		}

		try {
			for(String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
				Song song = parse(line);

				if(song != null) {
					saved.add(song);
				}
			}

			MainJam.LOGGER.info("Loaded {} saved songs from {}", saved.size(), file);
		} catch (IOException e) {
			//A missing favourites list is a nuisance, not a reason to break the mod.
			MainJam.LOGGER.error("Could not read {}", file, e);
		}
	}

	//Hand edited files are expected, so anything unreadable is skipped rather than fatal.
	private static Song parse(String line) {
		if(line == null || line.isBlank() || line.startsWith("#")) {
			return null;
		}

		String[] fields = line.split("\t", 3);
		String url = fields[0].trim();

		//The same check the rest of the mod uses before handing a url to yt-dlp.
		if(!com.retrotechie.MusicJam.Station.StationProtocol.isSafeUrl(url)) {
			MainJam.LOGGER.warn("Skipping a saved entry that is not an http(s) link: {}", url);
			return null;
		}

		String title = fields.length > 1 && !fields[1].isBlank() ? fields[1].trim() : url;
		int duration = fields.length > 2 ? SongRuntime.parseDuration(fields[2].trim()) : 0;

		return new Song(url, title, duration);
	}

	private static void save() {
		Path file = path();

		try {
			Files.createDirectories(file.getParent());

			List<String> lines = new ArrayList<>(saved.size() + 1);
			lines.add("# JamCraft saved songs. One per line: url<tab>title<tab>seconds");

			for(Song song : saved) {
				//Tabs separate the fields, so they cannot be allowed inside one.
				lines.add(song.getSongUrl() + "\t" + song.getSongTitle().replace('\t', ' ') + "\t" + song.getDuration());
			}

			Files.write(file, lines, StandardCharsets.UTF_8);
		} catch (IOException e) {
			MainJam.LOGGER.error("Could not save {}", file, e);
		}
	}
}
