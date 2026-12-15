package com.retrotechie.MusicJam.Station;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.retrotechie.MusicJam.MainJam;
import com.retrotechie.resources.JamConfig;

import net.minecraft.client.Minecraft;

/**
 * The relay's list of public stations.
 *
 * <p>A station is private by default and appears here only because its host asked to be listed.
 * That matters more than it sounds: a listing carries the join code in the clear, because there is
 * no other way for somebody who has never spoken to the host to derive the key. So a public station
 * is one the relay's operator could read, and a private one is not - see {@link StationCrypto}.
 *
 * <p>Nothing in this class trusts what comes back. The list is another player's text, arriving
 * through a machine this client does not control, so the body is read with a hard limit, every
 * field is bounded, and a code that is not a code takes its whole entry out of the list.
 */
public class StationDirectory {

	/** One station, exactly as the directory describes it. */
	public static class Entry {
		public String name = "";
		public String code = "";
		public String playing = "";
		public int listeners;

		/** What the browser shows as the station's name. */
		public String title() {
			return name + "'s station";
		}
	}

	//A directory of a hundred stations is a few kilobytes. Anything remotely near this is either
	//broken or hostile, and either way it is not worth reading into memory.
	private static final int MAX_BODY = 256 * 1024;

	private static final int MAX_ENTRIES = 100;
	private static final int MAX_NAME = 64;
	private static final int MAX_PLAYING = 120;

	private static final Gson GSON = new Gson();

	/**
	 * Fetches the directory off the client thread.
	 *
	 * <p>The callback runs on the client thread, with the stations and an error. Exactly one of
	 * those is meaningful: an empty list with no error means the relay is up and nobody is public,
	 * which reads very differently in a screen from a relay that could not be reached at all.
	 */
	public static void fetch(BiConsumer<List<Entry>, String> onDone) {
		String relay = JamConfig.get().relayUrl;

		if(relay.isBlank()) {
			finish(onDone, List.of(), "No relay is set. Try /jamcraft config relay default.");
			return;
		}

		Thread worker = new Thread(() -> {
			try {
				finish(onDone, load(relay), null);
			} catch (Exception e) {
				MainJam.LOGGER.warn("Could not read the station list from {}", relay, e);
				finish(onDone, List.of(), "Could not reach the relay: " + message(e));
			}
		}, "JamCraft-station-list");

		worker.setDaemon(true);
		worker.start();
	}

	//Blocking. Only ever called on the thread above.
	private static List<Entry> load(String relay) throws IOException, InterruptedException, URISyntaxException {
		HttpRequest.Builder request = HttpRequest.newBuilder(directoryUri(relay))
				.timeout(Duration.ofSeconds(10))
				.header("Accept", "application/json")
				.GET();

		//The token belongs in a header, not the address: addresses end up in proxy logs.
		String token = JamConfig.get().token();

		if(!token.isBlank()) {
			request.header("X-Jam-Token", token);
		}

		//StationRelay's client, reused deliberately: this talks to the same relay as the station.
		HttpResponse<InputStream> response = StationRelay.HTTP.send(request.build(),
				HttpResponse.BodyHandlers.ofInputStream());

		if(response.statusCode() == 403) {
			throw new IOException("the relay refused the token");
		}

		//The station list is newer than the relay itself, so an older relay answers 404 here while
		//working perfectly well for stations.
		if(response.statusCode() == 404) {
			throw new IOException("this relay has no station list, so it needs updating");
		}

		if(response.statusCode() != 200) {
			throw new IOException("the relay answered " + response.statusCode());
		}

		try (InputStream body = response.body()) {
			return parse(read(body));
		}
	}

	/**
	 * Turns <code>wss://host/station</code> into <code>https://host/stations</code>.
	 *
	 * <p>The directory is plain HTTP on the same relay, so the address is derived rather than
	 * configured: one setting to get wrong instead of two.
	 */
	private static URI directoryUri(String relay) throws URISyntaxException {
		URI socket = new URI(relay);
		String scheme = "wss".equalsIgnoreCase(socket.getScheme()) ? "https" : "http";

		String path = socket.getPath() == null ? "" : socket.getPath();
		//Keeps working for a relay mounted under a prefix, for example /jam/station.
		path = path.endsWith("/station") ? path + "s" : "/stations";

		return new URI(scheme, socket.getAuthority(), path, null, null);
	}

	//Bounded on purpose: readAllBytes on a stream from someone else's server is an out of memory
	//error waiting for a bad day.
	private static String read(InputStream body) throws IOException {
		byte[] raw = body.readNBytes(MAX_BODY + 1);

		if(raw.length > MAX_BODY) {
			throw new IOException("the station list was longer than " + MAX_BODY + " bytes");
		}

		return new String(raw, StandardCharsets.UTF_8);
	}

	private static List<Entry> parse(String json) throws IOException {
		Directory directory;

		try {
			directory = GSON.fromJson(json, Directory.class);
		} catch (JsonParseException e) {
			throw new IOException("the relay sent something that is not a station list");
		}

		List<Entry> stations = new ArrayList<>();

		if(directory == null || directory.stations == null) {
			return stations;
		}

		for(Entry entry : directory.stations) {
			if(entry == null) {
				continue;
			}

			//The code is what a Join button hands to StationCrypto, so an entry whose code is not a
			//code is useless at best and is dropped rather than shown.
			String code = StationCrypto.normalise(entry.code);

			if(code.isEmpty()) {
				continue;
			}

			entry.code = code;
			entry.name = clean(entry.name, MAX_NAME);
			entry.playing = clean(entry.playing, MAX_PLAYING);
			entry.listeners = Math.max(0, Math.min(StationProtocol.MAX_MEMBERS, entry.listeners));

			if(entry.name.isEmpty()) {
				continue;
			}

			stations.add(entry);

			if(stations.size() >= MAX_ENTRIES) {
				break;
			}
		}

		return stations;
	}

	//These strings are drawn in this player's game, so anything that is not printable text goes.
	private static String clean(String value, int max) {
		if(value == null) {
			return "";
		}

		StringBuilder kept = new StringBuilder(Math.min(value.length(), max));

		for(int index = 0; index < value.length() && kept.length() < max; index++) {
			char character = value.charAt(index);

			//Also drops the section sign, which is Minecraft's formatting escape: a title full of
			//those would otherwise recolour the screen it is drawn on.
			if(character >= ' ' && character != 0x7F && character != '§') {
				kept.append(character);
			}
		}

		return kept.toString().trim();
	}

	private static void finish(BiConsumer<List<Entry>, String> onDone, List<Entry> stations, String error) {
		Minecraft.getInstance().execute(() -> onDone.accept(stations, error));
	}

	private static String message(Exception e) {
		return e.getMessage() == null ? e.toString() : e.getMessage();
	}

	/** What the relay actually sends: <code>{"stations":[...]}</code>. */
	private static class Directory {
		List<Entry> stations;
	}
}
