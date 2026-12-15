package com.retrotechie.MusicJam.Station;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.retrotechie.MusicJam.MainJam;
import com.retrotechie.MusicJam.Song;
import com.retrotechie.MusicJam.Station.StationProtocol.Message;
import com.retrotechie.resources.JamConfig;
import com.retrotechie.resources.MessageHelper;
import com.retrotechie.resources.SongManager;

import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;

/**
 * This client's side of a radio station: which transport it is on, and keeping local playback in
 * step with whatever the station says is on air.
 *
 * <p>It holds no authority. The host decides everything and sends the whole station state; this
 * only reacts. Each listener streams the song from its source itself, so what crosses the network
 * is a link, a title and a length - never audio.
 *
 * <p>There are two ways to be in a station, and the rest of the mod does not care which:
 * <ul>
 * <li><b>Direct</b> - a TCP connection straight to the host's client. Works on any server,
 * including vanilla, because the game server is not involved at all. Needs the host to be
 * reachable at an address.</li>
 * <li><b>Server</b> - through a game server that also has JamCraft. No addresses or ports, and
 * names come from the server, but only works where the server has the mod.</li>
 * </ul>
 */
public class StationClient {

	private static final int CONNECT_TIMEOUT_MS = 8000;

	private enum Mode {
		/** Not in a station. */
		NONE,
		/** Hosting one on this machine over a socket. */
		HOSTING,
		/** Connected to someone else's socket. */
		DIRECT,
		/** In a station run by the game server. */
		SERVER,
		/** Hosting one through a relay, for players who cannot reach each other directly. */
		RELAY_HOST,
		/** Tuned in to someone else's relayed station. */
		RELAY_GUEST
	}

	private static volatile Mode mode = Mode.NONE;

	//The most recent state, or null before one has arrived.
	private static volatile Message current;

	//Our connection when Mode.DIRECT.
	private static volatile Socket socket;
	private static volatile BufferedWriter out;

	//The url this client actually started, so repeated state messages (someone joining, a role
	//change) do not restart the song that is already playing.
	private static volatile String playingUrl = "";

	//What joinStation() was last given, so a listener who leaves a server can be put back.
	private static volatile String directAddress = "";

	//Set when the connection to the server ends. Fabric can report that on a network thread, and
	//Minecraft drops every task queued for the client thread as it disconnects, so it is left for
	//tick() to act on rather than queued.
	private static volatile boolean leftServer = false;

	//Puts this player back in the station they stepped out of on leaving a server, or null.
	private static Runnable rejoin;

	public static void register() {
		ClientPlayNetworking.registerGlobalReceiver(StationPacket.TYPE,
				(payload, context) -> receive(payload.json()));

		//Only a real disconnect fires these. A proxy (BungeeCord, Velocity) moving the player to
		//another server keeps the connection open and goes through configuration again instead.
		//The second covers being dropped part way through that move.
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> leftServer = true);
		ClientConfigurationConnectionEvents.DISCONNECT.register((handler, client) -> leftServer = true);

		//That move, or the first connection. A server hosted station belongs to the server it is
		//on, so a move to another one has to forget it. Nothing else changes on a move.
		ClientConfigurationConnectionEvents.START.register((handler, client) -> {
			if(mode == Mode.SERVER) {
				stationClosed();
			}
		});

		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> joinedServer());
	}

	/** Client tick. Acts on the player having left a server. */
	public static void tick() {
		if(!leftServer) {
			return;
		}

		leftServer = false;

		switch(mode) {
			//A server hosted station stays behind with its server.
			case SERVER -> stationClosed();
			//A listener steps out, and goes back in on reaching the next server.
			case RELAY_GUEST -> {
				String code = StationRelay.joinCode();
				rejoin = () -> joinRelay(code);
				StationRelay.close();
				stationClosed();
			}
			case DIRECT -> {
				String address = directAddress;
				rejoin = () -> joinStation(address);
				send(Message.of("leave"));
				stationClosed();
			}
			//A host is the station, so it stays up for its listeners. SongManager keeps its songs
			//moving meanwhile, see SongManager.hold().
			default -> { }
		}

		SongManager.hold();
	}

	//The first connection, a reconnect after leaving, or arriving after a proxy's move.
	private static void joinedServer() {
		//A leave the tick has not got to yet still comes first.
		tick();
		SongManager.carryOn();

		Runnable back = rejoin;
		rejoin = null;

		if(back != null) {
			back.run();
		}
	}

	//--- starting and joining -------------------------------------------------------------------

	/** Opens a station on this machine, reachable by address. Works on any server. */
	public static void hostStation(int port) {
		if(busy()) {
			return;
		}

		mode = Mode.HOSTING;

		//Undo the mode when the port was refused, or every later attempt would be told it is
		//already hosting something that never actually opened.
		if(!StationHost.open(playerName(), port)) {
			mode = Mode.NONE;
		}
	}

	/** Connects straight to someone else's station. Address is "host" or "host:port". */
	public static void joinStation(String address) {
		if(busy()) {
			return;
		}

		directAddress = address;
		String target = address.trim();
		int port = StationProtocol.DEFAULT_PORT;

		//IPv6 literals would need brackets, which this deliberately does not try to parse.
		int colon = target.lastIndexOf(':');
		if(colon > 0 && colon == target.indexOf(':')) {
			try {
				port = Integer.parseInt(target.substring(colon + 1).trim());
				target = target.substring(0, colon).trim();
			} catch (NumberFormatException e) {
				localError("That port is not a number.");
				return;
			}
		}

		final String hostAddress = target;
		final int hostPort = port;

		//Connecting blocks, and must never do so on the client thread.
		Thread connect = new Thread(() -> openConnection(hostAddress, hostPort), "JamCraft-station-connect");
		connect.setDaemon(true);
		connect.start();
	}

	/** Opens a station run by the game server. Only works where the server has JamCraft. */
	public static void createServerStation() {
		if(busy() || !requireServerSupport()) {
			return;
		}

		mode = Mode.SERVER;
		sendServer(Message.of("create"));
	}

	/** Tunes in to a station run by the game server. */
	public static void tuneServerStation(String hostName) {
		if(busy() || !requireServerSupport()) {
			return;
		}

		mode = Mode.SERVER;

		Message hello = Message.of("hello");
		hello.target = hostName;
		sendServer(hello);
	}

	/**
	 * Opens a station on the configured relay and shows the join code. This is the ordinary way to
	 * start a station, because it is the only one that works without forwarding a port.
	 *
	 * <p>The code is the only secret involved: it names the room and derives the key the messages
	 * are encrypted with, so anyone holding it can tune in and the relay itself cannot.
	 *
	 * <p><code>listed</code> puts the station in the relay's public directory, which hands over the
	 * code - and therefore the key - so that strangers can find it. A listed station is not private
	 * from whoever runs the relay, which is why it is asked for rather than assumed.
	 */
	public static void hostRelay(boolean listed) {
		if(busy() || !requireRelay()) {
			return;
		}

		String code = StationCrypto.newCode();
		mode = Mode.RELAY_HOST;

		StationRelay.host(JamConfig.get().relayUrl, JamConfig.get().token(), code, playerName(), listed);

		if(listed) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.GOLD
					+ "This station is public: anyone browsing the relay can see it and tune in,"
					+ " and the relay is given the code. Use /jamcraft station private to take it off the list."));
		}

		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "Share this code: "
						+ ChatFormatting.DARK_AQUA + code + ChatFormatting.GRAY + " (click to copy)")
				.withStyle(style -> style
						.withClickEvent(new ClickEvent.CopyToClipboard(code))
						.withUnderlined(true)));
	}

	/**
	 * Tunes in to a relayed station with the code its host shared, or the code a listing carried.
	 *
	 * <p>Returns false when the attempt never left this client, so the station browser can stay
	 * open on a refusal instead of closing over the explanation.
	 */
	public static boolean joinRelay(String code) {
		if(busy() || !requireRelay()) {
			return false;
		}

		mode = Mode.RELAY_GUEST;
		StationRelay.join(JamConfig.get().relayUrl, JamConfig.get().token(), code, playerName());
		return true;
	}

	/**
	 * Lists or unlists the station this client is hosting on the relay.
	 *
	 * <p>Only a relayed station can be listed. A direct one has no directory to be in, and a
	 * server hosted one is already visible to everybody on that server.
	 */
	public static void setListed(boolean listed) {
		if(mode != Mode.RELAY_HOST) {
			localError(mode == Mode.NONE
					? "You are not hosting a station."
					: "Only a relay station can be listed. Start one with /jamcraft station host.");
			return;
		}

		StationRelay.setListed(listed);

		localMessage(listed
				? "Your station is now public. The relay has the code, so anyone browsing can tune in."
				: "Your station is private again. It is off the list, and only the code gets anyone in.");
	}

	/** True when this client is hosting a relayed station, so it can be listed or unlisted. */
	public static boolean isRelayHost() {
		return mode == Mode.RELAY_HOST;
	}

	/** True when the station this client hosts is in the relay's public directory. */
	public static boolean isListed() {
		return mode == Mode.RELAY_HOST && StationRelay.isListed();
	}

	private static boolean requireRelay() {
		if(!JamConfig.get().relayUrl.isBlank()) {
			return true;
		}

		localError("No relay is set. Put one back with /jamcraft config relay default,"
				+ " or host on your own machine with /jamcraft station local host.");
		return false;
	}

	/** True when the game server has JamCraft, so server hosted stations are possible here. */
	public static boolean serverSupported() {
		return ClientPlayNetworking.canSend(StationPacket.TYPE);
	}

	private static boolean requireServerSupport() {
		if(serverSupported()) {
			return true;
		}

		localError("This server does not have JamCraft, so it cannot host stations. "
				+ "Use /jamcraft station host instead, which goes through the relay.");
		return false;
	}

	private static boolean busy() {
		if(mode == Mode.NONE) {
			return false;
		}

		localError("Leave your current station first.");
		return true;
	}

	private static void openConnection(String address, int port) {
		Socket opened = new Socket();

		try {
			opened.connect(new InetSocketAddress(address, port), CONNECT_TIMEOUT_MS);

			BufferedWriter writer = new BufferedWriter(
					new OutputStreamWriter(opened.getOutputStream(), StandardCharsets.UTF_8));

			socket = opened;
			out = writer;
			mode = Mode.DIRECT;

			Message hello = Message.of("hello");
			hello.name = playerName();
			send(hello);

			Thread reader = new Thread(() -> readLoop(opened), "JamCraft-station-listen");
			reader.setDaemon(true);
			reader.start();

			localMessage("Tuned in to " + address + ".");
		} catch (IOException e) {
			MainJam.LOGGER.warn("Could not reach a station at {}:{}", address, port, e);
			localError("Could not reach a station at " + address + ":" + port + " (" + e.getMessage() + ")");
			closeQuietly(opened);
			mode = Mode.NONE;
		}
	}

	private static void readLoop(Socket connection) {
		try (Reader in = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
			while(true) {
				String line = StationProtocol.readLine(in, StationProtocol.MAX_LINE);

				if(line == null) {
					break;
				}

				if(!line.isBlank()) {
					receive(line);
				}
			}
		} catch (IOException e) {
			MainJam.LOGGER.debug("Station connection ended", e);
		} finally {
			//Only tear down if this is still the live connection, not one already replaced.
			if(socket == connection) {
				stationClosed();
				localMessage("The station connection closed.");
			}
		}
	}

	/** Leaves, or closes the station when this client is the one hosting it. */
	public static void leaveStation() {
		switch(mode) {
			case HOSTING -> StationHost.close();
			case DIRECT -> {
				send(Message.of("leave"));
				stationClosed();
				localMessage("Tuned out.");
			}
			case SERVER -> {
				sendServer(Message.of("leave"));
				stationClosed();
				localMessage("Tuned out.");
			}
			case RELAY_HOST, RELAY_GUEST -> {
				StationRelay.close();
				stationClosed();
				localMessage("Tuned out.");
			}
			case NONE -> localError("You are not in a station.");
		}
	}

	//--- messages --------------------------------------------------------------------------

	/** Sends to whoever is running the station, by whichever route this client is on. */
	public static void send(Message message) {
		switch(mode) {
			case HOSTING -> StationHost.fromLocal(message);
			case SERVER -> sendServer(message);
			case RELAY_HOST -> StationRelay.fromLocal(message);
			case RELAY_GUEST -> StationRelay.sendToHost(message);
			case DIRECT -> {
				BufferedWriter writer = out;

				if(writer == null) {
					localError("You are not in a station.");
					return;
				}

				try {
					writer.write(StationProtocol.encode(message));
					writer.write('\n');
					writer.flush();
				} catch (IOException e) {
					MainJam.LOGGER.warn("Could not reach the station host", e);
					stationClosed();
					localError("Lost the connection to the station.");
				}
			}
			case NONE -> localError("You are not in a station. Try /jamcraft station host, or join <code>.");
		}
	}

	private static void sendServer(Message message) {
		if(!serverSupported()) {
			localError("This server cannot carry station messages.");
			return;
		}

		ClientPlayNetworking.send(new StationPacket(StationProtocol.encode(message)));
	}

	/** One line from the station. Called from a socket thread, the host thread, or networking. */
	public static void receive(String line) {
		Message message = StationProtocol.decode(line);

		if(message == null) {
			MainJam.LOGGER.warn("The station sent something unreadable");
			return;
		}

		switch(message.type) {
			case "state" -> onState(message);
			case "msg" -> localMessage(message.text);
			case "error" -> localError(message.text);
			case "closed" -> {
				stationClosed();
				localMessage("The station has closed.");
			}
			default -> MainJam.LOGGER.debug("Unknown station message: {}", message.type);
		}
	}

	private static void onState(Message state) {
		//The first state is the real confirmation: the relay only proves the connection, while
		//this proves the station itself accepted us and says what we are in it.
		boolean first = current == null;
		current = state;

		if(first && role() != StationRole.OWNER) {
			localMessage("Connected to " + state.host + "'s station as " + role().display() + ".");
		}

		//In a station, but nothing on air.
		if(state.url == null || state.url.isBlank()) {
			if(!playingUrl.isEmpty()) {
				playingUrl = "";
				Minecraft.getInstance().execute(SongManager::stopAll);
			}

			return;
		}

		if(state.url.equals(playingUrl)) {
			return;
		}

		//A station is run by another player, so its links are untrusted input that would otherwise
		//become arguments to yt-dlp. Checked against THIS player's source list, not the host's: a
		//listener decides what their own machine fetches. See StationProtocol.isStationSource.
		if(!StationProtocol.isStationSource(state.url)) {
			//Remembered as though it were playing, so the refusal is said once per song rather than
			//again with every state message after it - somebody joining, a role change, a request.
			boolean wasPlaying = !playingUrl.isEmpty();
			playingUrl = state.url;

			//The station has moved on, and carrying on with the previous song would leave this
			//listener out of step without saying so.
			if(wasPlaying) {
				Minecraft.getInstance().execute(SongManager::stopAll);
			}

			String host = StationProtocol.hostOf(state.url);
			MainJam.LOGGER.warn("Refusing a station link from {}", host.isEmpty() ? "an unreadable address" : host);

			localError(host.isEmpty()
					? "The station sent a link that does not look safe, so it was not played."
					: "Skipped a song from " + host + ", which is not on your list of sites stations may play from."
							+ " If you trust it, add it to extraStationSources in config/jamcraft.json.");
			return;
		}

		playingUrl = state.url;
		String title = state.title == null || state.title.isBlank() ? state.url : state.title;

		MainJam.LOGGER.info("Station is playing {} ({}s in)", title, state.elapsed);

		//Late joiners come in part way through, which is what makes this a radio rather than
		//everyone starting the same song at a different time.
		Song song = new Song(state.url, title, state.duration);
		Minecraft.getInstance().execute(() -> SongManager.playNow(song, state.elapsed));
	}

	/**
	 * Called by SongManager when a song runs out.
	 *
	 * <p>True means a station is driving playback, so the local queue must not advance. The owner
	 * is the one that reports the end, because nothing else knows: the station has no audio, and
	 * if every listener reported it the queue would jump several songs at once.
	 */
	public static boolean handleSongEnded() {
		if(mode == Mode.NONE) {
			return false;
		}

		if(role() == StationRole.OWNER && !playingUrl.isEmpty()) {
			Message ended = Message.of("ended");
			ended.url = playingUrl;
			send(ended);
		}

		playingUrl = "";
		return true;
	}

	/**
	 * Asks the station to send its state again, and forgets what was playing locally so the reply
	 * restarts it. Used after something local (a sample, losing the sound channel) interrupted the
	 * station's own song. False when not in a station, so there was nothing to ask.
	 */
	public static boolean resync() {
		if(mode == Mode.NONE) {
			return false;
		}

		playingUrl = "";
		send(Message.of("sync"));
		return true;
	}

	/** Called when the station goes away, from either end. */
	public static void stationClosed() {
		closeQuietly(socket);
		socket = null;
		out = null;
		current = null;
		mode = Mode.NONE;

		if(!playingUrl.isEmpty()) {
			playingUrl = "";
			Minecraft.getInstance().execute(SongManager::stopAll);
		}
	}

	public static void localMessage(String text) {
		if(text != null && !text.isBlank()) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "[Radio] " + ChatFormatting.WHITE + text));
		}
	}

	public static void localError(String text) {
		if(text != null && !text.isBlank()) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "[Radio] " + text));
		}
	}

	private static void closeQuietly(Socket connection) {
		if(connection == null) {
			return;
		}

		try {
			connection.close();
		} catch (IOException e) {
			MainJam.LOGGER.debug("Could not close the station connection", e);
		}
	}

	private static String playerName() {
		return Minecraft.getInstance().getUser().getName();
	}

	//--- what the commands and the radio screen read -------------------------------------------

	/** True once the station state is actually known, which is what the screens should show. */
	public static boolean isActive() {
		return current != null;
	}

	public static StationRole role() {
		Message state = current;

		if(state == null) {
			return StationRole.MEMBER;
		}

		StationRole role = StationRole.parse(state.role);
		return role == null ? StationRole.MEMBER : role;
	}

	public static String hostName() {
		Message state = current;
		return state == null || state.host == null ? "" : state.host;
	}

	public static String nowPlaying() {
		Message state = current;
		return state == null || state.title == null ? "" : state.title;
	}

	public static List<String> members() {
		Message state = current;
		return state == null || state.members == null ? List.of() : new ArrayList<>(state.members);
	}

	public static List<String> queue() {
		Message state = current;
		return state == null || state.queue == null ? List.of() : new ArrayList<>(state.queue);
	}

	public static int skipRequests() {
		Message state = current;
		return state == null ? 0 : state.skipRequests;
	}
}
