package com.retrotechie.resources;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import com.retrotechie.MusicJam.MainJam;
import com.retrotechie.MusicJam.Station.StationProtocol;

import net.fabricmc.loader.api.FabricLoader;

/**
 * JamCraft's saved settings, in <code>config/jamcraft.json</code>.
 *
 * <p>The file is written on first launch so there is always something to hand edit, and rewritten
 * whenever a setting is changed from in game.
 */
public class JamConfig {

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** The relay JamCraft ships pointed at, so stations work out of the box. */
	public static final String DEFAULT_RELAY = "wss://relay.jamcraft.party/station";

	//Every public field below is a setting, and its initial value is the default. Gson leaves
	//anything the file does not mention alone, so adding a setting here does not invalidate a
	//config written by an older version of the mod.
	public int volume = 100;
	public boolean shuffle = false;

	/**
	 * Which half of the mod's interface is in use.
	 *
	 * <p>True (GUI mode) keeps chat clear: routine status messages are silenced and the radio
	 * screen is where playback is watched and driven. False (chat mode) is the reverse - the
	 * screens are disabled and everything is reported in chat.
	 *
	 * <p>Two things ignore this deliberately. Failures and search results are still printed in
	 * either mode, because neither has a screen to appear on. And the volume slider in
	 * Options &gt; Music &amp; Sounds stays there in both modes.
	 */
	public boolean guiMode = true;

	/**
	 * The relay to use for radio stations between players who cannot reach each other directly.
	 *
	 * <p>This is the default route for a station, because it is the only one that works without
	 * anybody forwarding a port. Empty turns it off, leaving the direct and server hosted
	 * transports. A relay never sees what it carries: see StationCrypto.
	 *
	 * <p>A config written by an older version keeps whatever address it already had, since Gson
	 * only fills in fields the file does not mention. <code>/jamcraft config relay default</code>
	 * puts it back to the address below.
	 */
	public String relayUrl = DEFAULT_RELAY;
	
	public String relayToken = "";

	/** The built-in relay's token. Ships in every copy of the mod, so it keeps out random scanners, not players. */
	private static final String DEFAULT_TOKEN = "5e2c2b7e4411936dc9537c14fbd476d3541bfed39e232498";

	/**
	 * The token to send. Blank falls back to the built-in token, but only for the built-in relay:
	 * existing config files already say "relayToken": "", which Gson keeps over any field default.
	 */
	public String token() {
		if(!relayToken.isBlank()) {
			return relayToken;
		}

		return DEFAULT_RELAY.equals(relayUrl) ? DEFAULT_TOKEN : "";
	}

	/**
	 * Sites a radio station may play from, on top of the built in ones in
	 * StationProtocol.STATION_SOURCES. One domain each, like "example.com", which also covers its
	 * subdomains.
	 *
	 * <p>This decides what <b>your</b> game will fetch. Every listener checks a station's links
	 * against their own list, so a site added here plays for you and for anyone else who added it,
	 * and is skipped by everyone who did not. Songs you play yourself are not limited by it at all.
	 */
	public List<String> extraStationSources = new ArrayList<>();

	private static JamConfig active = new JamConfig();

	public static JamConfig get() {
		return active;
	}

	/** Where the settings live, so the config command can point at it. */
	public static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve("jamcraft.json");
	}

	/**
	 * Loads the config, then applies it to the things that actually use it. A missing, empty or
	 * corrupt file is replaced with defaults rather than failing: losing settings is a far better
	 * outcome than a mod that will not start.
	 */
	public static void load() {
		Path file = path();

		if(Files.isRegularFile(file)) {
			try(Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				JamConfig read = GSON.fromJson(reader, JamConfig.class);

				//Gson returns null for an empty file rather than throwing.
				if(read != null) {
					active = read;
				} else {
					MainJam.LOGGER.warn("{} is empty, using defaults.", file);
				}
			} catch (IOException | JsonParseException e) {
				MainJam.LOGGER.error("Could not read {}, using defaults.", file, e);
			}
		}

		active.clamp();
		apply();

		//Also writes the file the first time the mod runs, and repairs a broken one.
		save();
	}

	//Pushes the loaded values into the code that reads them at runtime.
	private static void apply() {
		SongManager.setVolume(active.volume);
		SongManager.shuffle = active.shuffle;

		List<String> sources = new ArrayList<>();

		for(String entry : active.extraStationSources) {
			String domain = StationProtocol.sourceDomain(entry);

			//Said in the log rather than dropped silently, or a typo looks like the setting is broken.
			if(domain.isEmpty()) {
				MainJam.LOGGER.warn("Ignoring \"{}\" in extraStationSources: use a plain domain like example.com", entry);
			} else {
				sources.add(domain);
			}
		}

		StationProtocol.setExtraSources(sources);
	}

	/** Hand edited files cannot be trusted to hold sensible numbers. */
	private void clamp() {
		volume = Math.max(0, Math.min(100, volume));

		//"extraStationSources": null is valid JSON, and Gson takes it at its word.
		if(extraStationSources == null) {
			extraStationSources = new ArrayList<>();
		}
	}

	/**
	 * Writes the config back out. Called when a setting changes rather than on every frame of a
	 * slider drag, so this stays a handful of writes per session.
	 */
	public static void save() {
		Path file = path();

		try {
			Files.createDirectories(file.getParent());

			try(Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				GSON.toJson(active, writer);
			}
		} catch (IOException | JsonParseException e) {
			MainJam.LOGGER.error("Could not save {}", file, e);
		}
	}
}
