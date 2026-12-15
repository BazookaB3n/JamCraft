package com.retrotechie.MusicJam.Station;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

/**
 * What a radio station says to itself over the wire.
 *
 * <p>Minecraft's own networking cannot carry this. A vanilla server's
 * <code>handleCustomPayload</code> is an empty method: a custom packet from one client is
 * discarded, never forwarded, so client to client messaging through the game server needs a mod
 * on that server. A station therefore runs beside Minecraft rather than through it, on its own
 * TCP connection between the players' machines, and works on any server at all - vanilla,
 * modded, or none.
 *
 * <p>One JSON object per line, UTF-8. Deliberately boring: a station changes a handful of times
 * per song, so readability while debugging is worth far more than bytes on the wire.
 */
public class StationProtocol {

	/** Not a registered port, and clear of Minecraft's own 25565. */
	public static final int DEFAULT_PORT = 25566;

	//A peer is untrusted, so anything read from one is bounded before it is allocated.
	public static final int MAX_LINE = 8192;
	public static final int MAX_MEMBERS = 32;
	public static final int MAX_QUEUE = 64;

	private static final Gson GSON = new Gson();

	/**
	 * The sites a radio station may play from, before anything a player adds in the config.
	 *
	 * <p>Each one also covers its subdomains, so youtube.com takes in www., m. and music.youtube.com,
	 * and bandcamp.com takes in every artist.bandcamp.com page. Every entry is a site the yt-dlp
	 * JamCraft was tested with has an extractor for. Spotify, Apple Music, Deezer and Tidal are
	 * missing on purpose: their music is DRM protected and yt-dlp cannot play it, and a station
	 * link that cannot play leaves the station stuck on it.
	 */
	public static final List<String> STATION_SOURCES = List.of(
			"youtube.com", "youtu.be",
			"soundcloud.com", "bandcamp.com", "audiomack.com", "audius.co", "mixcloud.com",
			"vimeo.com", "dailymotion.com", "twitch.tv");

	//The player's own additions, already cleaned by sourceDomain. Set from the config on the client;
	//stays empty on a dedicated server, which has no JamCraft config to read.
	private static volatile List<String> extraSources = List.of();

	//A bare domain: letters, digits and hyphens, with at least one dot. Rules out "com" on its own,
	//which would otherwise let in half the internet.
	private static final Pattern DOMAIN = Pattern.compile("[a-z0-9-]+(\\.[a-z0-9-]+)+");

	/**
	 * One message, in both directions.
	 *
	 * <p>One loose shape rather than a class per message: the whole protocol is a dozen fields,
	 * and Gson leaves anything a message does not mention as null, so a receiver reads only the
	 * fields its own message type uses.
	 */
	public static class Message {
		public String type = "";

		//Client to host.
		public String name;
		public String url;
		public String title;
		public int duration;
		public String target;
		public String role;

		//Host to client.
		public String host;
		public String text;
		public int elapsed;
		public List<String> queue;
		public List<String> members;
		public int skipRequests;

		public static Message of(String type) {
			Message message = new Message();
			message.type = type;
			return message;
		}
	}

	public static String encode(Message message) {
		return GSON.toJson(message);
	}

	/** Null for anything that is not a message, which the callers treat as a bad peer. */
	public static Message decode(String line) {
		try {
			Message message = GSON.fromJson(line, Message.class);
			return message == null || message.type == null ? null : message;
		} catch (JsonParseException e) {
			return null;
		}
	}

	/**
	 * Whether a link that arrived over the network may be handed to yt-dlp.
	 *
	 * <p><b>This check is load bearing, do not remove it.</b> A url from a station becomes a
	 * command line argument to yt-dlp on every listener's machine. yt-dlp has options that run
	 * programs, <code>--exec</code> among them, and an argument beginning with a dash is read as
	 * an option rather than as a link. Without this, hosting a station would be a way to run
	 * commands on the machines of everyone who tuned in.
	 *
	 * <p>Anything that is not plainly an http or https url with a host is refused. The callers
	 * also pass the url after a <code>--</code> separator, so the two together mean a hostile
	 * string has to survive being both a valid url and positional.
	 */
	public static boolean isSafeUrl(String url) {
		if(url == null || url.isBlank() || url.length() > 512) {
			return false;
		}

		//Control characters have no business in a url and confuse everything downstream.
		for(int index = 0; index < url.length(); index++) {
			if(url.charAt(index) < 0x21 || url.charAt(index) == 0x7F) {
				return false;
			}
		}

		try {
			URI uri = new URI(url);
			String scheme = uri.getScheme();

			return uri.getHost() != null
					&& ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
		} catch (Exception e) {
			return false;
		}
	}

	/**
	 * Whether a link from a radio station may be played.
	 *
	 * <p>Stricter than {@link #isSafeUrl}, which it includes. That check stops a link being read as
	 * a yt-dlp option; this one also keeps a station to sites people actually share music from.
	 * Without it a host could point every listener's yt-dlp at a server of their own, which hands
	 * them each listener's IP address, or at an address inside the listener's own network such as
	 * their router, or at a file crafted to hit a bug in ffmpeg.
	 *
	 * <p>Only links from a station are held to this. What a player plays for themselves with
	 * <code>/jamcraft play</code> is their own business and only has to pass isSafeUrl.
	 *
	 * <p>The ceiling: yt-dlp follows redirects, so an open redirect on an allowed site could still
	 * send it elsewhere. This narrows what a host can reach to a handful of large sites; it does not
	 * make every link on them harmless.
	 */
	public static boolean isStationSource(String url) {
		if(!isSafeUrl(url)) {
			return false;
		}

		URI uri;

		try {
			uri = new URI(url);
		} catch (URISyntaxException e) {
			return false;
		}

		//No music link needs a username in it, and it is the classic way to make two parsers
		//disagree about the host: https://youtube.com@evil.com/ goes to evil.com.
		if(uri.getRawUserInfo() != null || uri.getHost() == null) {
			return false;
		}

		String host = uri.getHost().toLowerCase(Locale.ROOT);
		return matches(host, STATION_SOURCES) || matches(host, extraSources);
	}

	//The domain itself or anything under it. The dot matters: without it "evilyoutube.com" would
	//pass for youtube.com.
	private static boolean matches(String host, List<String> domains) {
		for(String domain : domains) {
			if(host.equals(domain) || host.endsWith("." + domain)) {
				return true;
			}
		}

		return false;
	}

	/** Replaces the player's additions. Each one should already have been through sourceDomain. */
	public static void setExtraSources(List<String> domains) {
		extraSources = List.copyOf(domains);
	}

	/**
	 * Turns whatever a player wrote in the config into a bare domain, or an empty string when it
	 * is not one. "https://www.Example.com/music" and "*.example.com" both become "example.com".
	 *
	 * <p>Empty rather than a best guess, so a typo can only ever fail to add a site and never
	 * accidentally add a broader one.
	 */
	public static String sourceDomain(String entry) {
		if(entry == null) {
			return "";
		}

		String domain = entry.trim().toLowerCase(Locale.ROOT);

		if(domain.contains("://")) {
			domain = hostOf(domain);
		} else if(domain.indexOf('/') >= 0) {
			domain = domain.substring(0, domain.indexOf('/'));
		}

		if(domain.startsWith("*.")) {
			domain = domain.substring(2);
		}

		if(domain.startsWith("www.")) {
			domain = domain.substring(4);
		}

		return DOMAIN.matcher(domain).matches() ? domain : "";
	}

	/**
	 * The site a link points at, lower case, for saying which one was refused. Empty when there is
	 * none. Safe to show: java.net.URI only returns a host made of letters, digits, dots and hyphens.
	 */
	public static String hostOf(String url) {
		try {
			String host = new URI(url).getHost();
			return host == null ? "" : host.toLowerCase(Locale.ROOT);
		} catch (URISyntaxException | NullPointerException e) {
			return "";
		}
	}

	/**
	 * Reads one line, giving up rather than growing without limit.
	 *
	 * <p>{@link java.io.BufferedReader#readLine()} would keep buffering until a newline arrives,
	 * so a peer that sends a gigabyte with no newline in it would be an out of memory error
	 * instead of a dropped connection.
	 */
	public static String readLine(Reader reader, int limit) throws IOException {
		StringBuilder line = new StringBuilder(128);

		while(true) {
			int next = reader.read();

			if(next < 0) {
				return line.isEmpty() ? null : line.toString();
			}

			if(next == '\n') {
				return line.toString();
			}

			if(next == '\r') {
				continue;
			}

			if(line.length() >= limit) {
				throw new IOException("peer sent a line longer than " + limit + " characters");
			}

			line.append((char) next);
		}
	}
}
