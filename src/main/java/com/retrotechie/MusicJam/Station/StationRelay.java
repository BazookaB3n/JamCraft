package com.retrotechie.MusicJam.Station;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.spec.SecretKeySpec;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.annotations.SerializedName;
import com.retrotechie.MusicJam.MainJam;
import com.retrotechie.MusicJam.Station.StationProtocol.Message;

/**
 * Runs a radio station through a relay, for players who cannot reach each other directly.
 *
 * <p>Both ends connect <em>outwards</em> to the relay, so nobody needs an open port or a fixed
 * address - which is the whole reason this exists, since {@link StationHost} needs the host to be
 * reachable and most home connections are not.
 *
 * <p>The relay only ever moves blobs. Everything is encrypted with a key derived from the join
 * code (see {@link StationCrypto}), and the relay is told only a hash of that code, so it cannot
 * read a single message it carries. The station rules are still {@link StationCore}, exactly as
 * with the other two transports.
 *
 * <p>All station state lives on {@link #LOGIC}, so none of it needs locking. The websocket's own
 * callbacks hand work over rather than doing it.
 */
public class StationRelay {

	private static final ExecutorService LOGIC = Executors.newSingleThreadExecutor(job -> {
		Thread thread = new Thread(job, "JamCraft-relay");
		thread.setDaemon(true);
		return thread;
	});

	//Package private so StationDirectory can share it: the directory lives on the same relay, and
	//one client means one connection pool and one set of timeouts.
	static final HttpClient HTTP = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(10))
			.build();

	private static final Gson GSON = new Gson();

	private static volatile WebSocket socket;
	private static volatile boolean hosting;
	private static volatile SecretKeySpec key;
	private static volatile String roomId = "";
	private static volatile String myName = "";

	//Hosting only, and only ever used by a public listing: the code in the clear, which is what
	//lets a stranger browsing the directory derive the key. Nothing sends this anywhere unless the
	//host asked to be listed. See setListed.
	private static volatile String joinCode = "";
	private static volatile boolean listed;

	//LOGIC thread only. What is on air, and what the relay was last told about it, so a station
	//that has not changed does not keep republishing itself.
	private static String lastPlaying = "";
	private static String publishedPlaying = "";

	//Hosting only: the station itself, and the two directions of the peer/name mapping. The relay
	//addresses listeners by an id it made up, while StationCore addresses them by name.
	private static StationCore station;
	private static final Map<String, String> nameByPeer = new HashMap<>();
	private static final Map<String, String> peerByName = new HashMap<>();

	//The JDK's websocket requires that one send completes before the next begins, so they queue.
	private static CompletableFuture<?> sendChain = CompletableFuture.completedFuture(null);

	public static boolean isConnected() {
		return socket != null;
	}

	public static boolean isHosting() {
		return hosting && socket != null;
	}

	/** The code of the station this client is in, or "" when it is in none. */
	static String joinCode() {
		return joinCode;
	}

	/**
	 * Opens a station on the relay. The code is the secret that both names and unlocks it.
	 *
	 * <p><code>listed</code> puts the station in the relay's public directory, which means handing
	 * the relay the join code so strangers can tune in - and the code is the key, so a listed
	 * station is one the relay's operator could read. That is the trade a public station makes, and
	 * it is why it has to be asked for.
	 */
	public static void host(String url, String token, String code, String playerName, boolean listed) {
		StationRelay.listed = listed;
		connect(url, token, code, playerName, true);
	}

	/** Tunes in to somebody else's relayed station. */
	public static void join(String url, String token, String code, String playerName) {
		connect(url, token, code, playerName, false);
	}

	private static void connect(String url, String token, String code, String playerName, boolean asHost) {
		String normalised = StationCrypto.normalise(code);

		if(normalised.isEmpty()) {
			StationClient.localError("That is not a station code.");
			return;
		}

		hosting = asHost;
		myName = playerName;
		joinCode = normalised;
		key = StationCrypto.key(normalised);
		roomId = StationCrypto.roomId(normalised);

		WebSocket.Builder builder = HTTP.newWebSocketBuilder()
				.connectTimeout(Duration.ofSeconds(10));

		//Sent as a header rather than in the address, because addresses end up in proxy logs.
		if(token != null && !token.isBlank()) {
			builder.header("X-Jam-Token", token);
		}

		URI target;

		try {
			target = URI.create(url);
		} catch (IllegalArgumentException e) {
			StationClient.localError("That relay address is not a URL: " + url);
			reset();
			return;
		}

		builder.buildAsync(target, new Relay()).whenComplete((ws, error) -> {
			if(error != null) {
				MainJam.LOGGER.warn("Could not reach the relay at {}", url, error);
				StationClient.localError("Could not reach the relay: " + rootMessage(error));
				LOGIC.execute(StationRelay::reset);
				StationClient.stationClosed();
			}
		});
	}

	/** The host's own client, which has no relay hop to make. */
	public static void fromLocal(Message message) {
		LOGIC.execute(() -> {
			if(station != null) {
				station.handle(myName, message);
			}
		});
	}

	/** A listener's message. The relay routes it to the host whatever "to" says. */
	public static void sendToHost(Message message) {
		LOGIC.execute(() -> relaySend("*", GSON.toJson(message)));
	}

	public static void close() {
		WebSocket open = socket;
		socket = null;

		if(open != null) {
			//Best effort: the connection is going either way.
			open.sendClose(WebSocket.NORMAL_CLOSURE, "done");
		}

		LOGIC.execute(StationRelay::reset);
	}

	private static void reset() {
		socket = null;
		hosting = false;
		station = null;
		key = null;
		roomId = "";
		joinCode = "";
		listed = false;
		lastPlaying = "";
		publishedPlaying = "";
		nameByPeer.clear();
		peerByName.clear();
	}

	//--- what arrives from the relay -----------------------------------------------------------

	private static void onLine(String line) {
		Wire wire;

		try {
			wire = GSON.fromJson(line, Wire.class);
		} catch (JsonParseException e) {
			MainJam.LOGGER.warn("The relay sent something unreadable", e);
			return;
		}

		if(wire == null || wire.t == null) {
			return;
		}

		switch(wire.t) {
			//Sent when the connection opens. The room request is already on its way, so there is
			//nothing to do but wait for "joined".
			case "ready" -> { }
			case "joined" -> onJoined();
			case "peer" -> { if(!wire.joined) { onPeerLeft(wire.peer); } }
			case "data" -> onData(wire.from, wire.data);
			case "error" -> StationClient.localError(wire.text);
			default -> MainJam.LOGGER.debug("Unknown relay message: {}", wire.t);
		}
	}

	private static void onJoined() {
		if(hosting) {
			station = new StationCore(StationRelay::deliver, myName);
			station.broadcast();
			StationClient.localMessage("Station is live on the relay.");

			if(listed) {
				sendListing(true);
			}

			return;
		}

		StationClient.localMessage("Connected to the relay, tuning in...");

		//A listener introduces itself; the host learns the name from this and nothing else.
		Message hello = Message.of("hello");
		hello.name = myName;
		relaySend("*", GSON.toJson(hello));
	}

	private static void onPeerLeft(String peerId) {
		if(!hosting || peerId == null) {
			return;
		}

		String name = nameByPeer.remove(peerId);

		if(name != null) {
			peerByName.remove(name);

			if(station != null) {
				station.leave(name);
			}
		}
	}

	private static void onData(String from, String data) {
		SecretKeySpec current = key;

		if(current == null || data == null) {
			return;
		}

		String json;

		try {
			json = StationCrypto.decrypt(current, data);
		} catch (Exception e) {
			//GCM authenticates, so this is either a wrong join code or a tampered message.
			//Neither is worth acting on, and a listener should not be told which.
			MainJam.LOGGER.warn("Could not decrypt a relayed message; wrong station code?");
			return;
		}

		if(!hosting) {
			StationClient.receive(json);
			return;
		}

		hostReceived(from, json);
	}

	//Hosting: work out who this came from, then let the station rules decide what it means.
	private static void hostReceived(String peerId, String json) {
		if(station == null || peerId == null) {
			return;
		}

		Message message;

		try {
			message = GSON.fromJson(json, Message.class);
		} catch (JsonParseException e) {
			return;
		}

		if(message == null || message.type == null) {
			return;
		}

		String name = nameByPeer.get(peerId);

		if(name == null) {
			//Nothing is accepted from a listener that has not introduced itself.
			if(!"hello".equals(message.type)) {
				return;
			}

			register(peerId, message.name);
			return;
		}

		station.handle(name, message);
	}

	private static void register(String peerId, String requested) {
		String name = requested == null ? "" : requested.trim();

		if(name.isEmpty() || name.length() > 64 || peerByName.containsKey(name)) {
			sendTo(peerId, error("That name is already tuned in, or is not usable."));
			return;
		}

		//Mapped BEFORE the join, because joining announces itself and broadcasts the station, and
		//deliver() can only find this listener once the mapping exists. Registering afterwards threw
		//away the new listener's first state message - the one saying they are in, what they are,
		//and what is playing - so a join looked like nothing had happened until the next song change
		//came along.
		nameByPeer.put(peerId, name);
		peerByName.put(name, peerId);

		if(station == null || !station.join(name)) {
			nameByPeer.remove(peerId);
			peerByName.remove(name);
			sendTo(peerId, error("That station would not take you."));
		}
	}

	//--- StationCore.Transport ------------------------------------------------------------------

	private static void deliver(String listener, String json) {
		//The host is its own listener and does not make a round trip to say so.
		if(listener.equals(myName)) {
			StationClient.receive(json);

			//Every state change passes through here exactly once, which makes it the one place the
			//directory can be kept current without StationCore knowing a relay exists.
			trackState(json);
			return;
		}

		String peerId = peerByName.get(listener);

		if(peerId != null) {
			sendTo(peerId, json);
		}
	}

	private static void sendTo(String peerId, String json) {
		relaySend(peerId, json);
	}

	//--- the public directory -------------------------------------------------------------------

	/**
	 * Lists or unlists this station while it is running.
	 *
	 * <p>Listing publishes the join code, so this is the moment a station stops being private. The
	 * relay is told nothing else it did not already have.
	 */
	public static void setListed(boolean on) {
		LOGIC.execute(() -> {
			if(!hosting) {
				return;
			}

			listed = on;
			sendListing(on);
		});
	}

	public static boolean isListed() {
		return listed;
	}

	//Called for every station state the host delivers to itself.
	private static void trackState(String json) {
		Message state = StationProtocol.decode(json);

		if(state == null || !"state".equals(state.type)) {
			return;
		}

		lastPlaying = state.title == null ? "" : state.title;

		//The listener count is the relay's own to count, so only a change of song is worth sending.
		if(listed && !lastPlaying.equals(publishedPlaying)) {
			sendListing(true);
		}
	}

	private static void sendListing(boolean on) {
		Wire wire = new Wire();
		wire.t = "publish";
		wire.listed = on;

		if(on) {
			wire.name = myName;
			wire.code = joinCode;
			wire.playing = lastPlaying;
		}

		raw(GSON.toJson(wire));
		publishedPlaying = on ? lastPlaying : "";
	}

	//--- talking to the relay ---------------------------------------------------------------

	private static void relaySend(String to, String json) {
		SecretKeySpec current = key;

		if(current == null) {
			return;
		}

		try {
			Wire wire = new Wire();
			wire.t = "send";
			wire.to = to;
			wire.data = StationCrypto.encrypt(current, json);

			raw(GSON.toJson(wire));
		} catch (Exception e) {
			MainJam.LOGGER.error("Could not encrypt a station message", e);
		}
	}

	//One send at a time: the JDK's websocket rejects a second sendText before the first finishes.
	private static synchronized void raw(String json) {
		WebSocket open = socket;

		if(open == null) {
			return;
		}

		sendChain = sendChain
				.thenCompose(ignored -> open.sendText(json, true))
				.handle((result, error) -> {
					//Swallowed rather than rethrown, or one failure would poison every later send.
					if(error != null) {
						MainJam.LOGGER.warn("Could not send to the relay", error);
					}

					return null;
				});
	}

	private static String error(String text) {
		Message message = Message.of("error");
		message.text = text;
		return GSON.toJson(message);
	}

	private static String rootMessage(Throwable error) {
		Throwable cause = error;

		while(cause.getCause() != null) {
			cause = cause.getCause();
		}

		return cause.getMessage() == null ? cause.toString() : cause.getMessage();
	}

	/**
	 * The relay's own wire format, which carries routing and nothing it can read - with the one
	 * exception of a public listing, which is plaintext on purpose so the directory can exist.
	 */
	private static class Wire {
		String t;
		String room;
		String to;
		String peer;
		String from;
		String text;
		String data;
		boolean host;
		boolean joined;

		//Public listings only.
		String name;
		String code;
		String playing;
		//"public" is a keyword, so the field cannot simply be called that.
		@SerializedName("public")
		boolean listed;
	}

	private static class Relay implements WebSocket.Listener {

		//A text message can arrive in pieces, and only the last one says so.
		private final StringBuilder partial = new StringBuilder();

		@Override
		public void onOpen(WebSocket ws) {
			socket = ws;
			ws.request(1);

			Wire wire = new Wire();
			wire.t = hosting ? "host" : "join";
			wire.room = roomId;
			raw(GSON.toJson(wire));
		}

		/**
		 * Answers the relay's keepalive.
		 *
		 * <p>Sent explicitly rather than trusting the JDK to do it, because the relay now uses
		 * ping and pong as its <em>only</em> liveness check: a missed pong is a dropped station
		 * within ten seconds. An extra pong, if the JDK sends one too, is simply ignored.
		 *
		 * <p>Returning the send's stage is what keeps the buffer valid until it has been written.
		 */
		@Override
		public CompletionStage<?> onPing(WebSocket ws, ByteBuffer message) {
			ws.request(1);
			return ws.sendPong(message);
		}

		@Override
		public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
			partial.append(data);

			if(last) {
				String line = partial.toString();
				partial.setLength(0);
				LOGIC.execute(() -> onLine(line));
			}

			ws.request(1);
			return null;
		}

		@Override
		public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
			MainJam.LOGGER.info("Relay connection closed: {} {}", statusCode, reason);
			LOGIC.execute(StationRelay::reset);
			StationClient.stationClosed();
			StationClient.localMessage("The relay connection closed.");
			return null;
		}

		@Override
		public void onError(WebSocket ws, Throwable error) {
			MainJam.LOGGER.warn("Relay connection failed", error);
			LOGIC.execute(StationRelay::reset);
			StationClient.stationClosed();
			StationClient.localError("Lost the relay connection: " + rootMessage(error));
		}
	}
}
