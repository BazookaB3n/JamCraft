package com.retrotechie.MusicJam.Station;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.retrotechie.MusicJam.MainJam;
import com.retrotechie.MusicJam.Station.StationProtocol.Message;

/**
 * Hosts a radio station on this machine, for other players' clients to connect to directly.
 *
 * <p>This is the transport that needs nothing from the game server: listeners open a plain TCP
 * connection to this one, so a station works on a vanilla server, a modded one, or none at all.
 * The rules live in {@link StationCore}; everything here is sockets.
 *
 * <p><b>Identity is by self reported name.</b> With no game server in the loop there is nobody to
 * vouch for anyone, so a listener says who they are and is believed. Fine for a station shared
 * with friends, and the reason the owner can see the listener list. It is not access control.
 * The server hosted alternative in {@link StationServer} does have real identities.
 *
 * <p>All station state is touched on {@link #LOGIC} alone, so none of it needs locking. Socket
 * threads only read, parse and hand over.
 */
public class StationHost {

	private static final ExecutorService LOGIC = Executors.newSingleThreadExecutor(job -> {
		Thread thread = new Thread(job, "JamCraft-station-host");
		thread.setDaemon(true);
		return thread;
	});

	//Name to connection. The owner maps to a null socket: it is this client, which has no socket.
	private static final Map<String, Peer> peers = new ConcurrentHashMap<>();

	private static volatile ServerSocket serverSocket;
	private static StationCore station;
	private static String ownerName = "";

	private record Peer(Socket socket, BufferedWriter out) { }

	public static boolean isHosting() {
		ServerSocket open = serverSocket;
		return open != null && !open.isClosed();
	}

	/** Returns false when the port could not be opened, so the caller can undo its own state. */
	public static boolean open(String hostName, int port) {
		if(isHosting()) {
			StationClient.localError("You are already hosting a station.");
			return false;
		}

		try {
			serverSocket = new ServerSocket(port);
		} catch (IOException e) {
			MainJam.LOGGER.error("Could not open a station on port {}", port, e);
			StationClient.localError("Could not open port " + port + ": " + e.getMessage()
					+ ". Something else may already be using it.");
			return false;
		}

		ownerName = hostName;
		peers.clear();
		peers.put(hostName, new Peer(null, null));

		LOGIC.execute(() -> {
			station = new StationCore(StationHost::deliver, hostName);
			station.broadcast();
		});

		Thread acceptor = new Thread(StationHost::acceptLoop, "JamCraft-station-accept");
		acceptor.setDaemon(true);
		acceptor.start();

		MainJam.LOGGER.info("Radio station listening on port {}", port);
		StationClient.localMessage("Station open on port " + port
				+ ". Friends tune in with /jamcraft station local join <your-address>"
				+ (port == StationProtocol.DEFAULT_PORT ? "" : ":" + port));
		return true;
	}

	public static void close() {
		ServerSocket open = serverSocket;
		serverSocket = null;

		if(open != null) {
			try {
				open.close();
			} catch (IOException e) {
				MainJam.LOGGER.debug("Could not close the station socket", e);
			}
		}

		LOGIC.execute(() -> {
			if(station != null) {
				station.closing();
				station = null;
			}

			for(Peer peer : peers.values()) {
				closeQuietly(peer);
			}

			peers.clear();
			ownerName = "";
		});

		StationClient.stationClosed();
	}

	/** The host's own client, which has no socket to travel over. */
	public static void fromLocal(Message message) {
		if(!isHosting()) {
			return;
		}

		LOGIC.execute(() -> {
			if(station != null) {
				station.handle(ownerName, message);
			}
		});
	}

	//--- sockets --------------------------------------------------------------------------------

	private static void acceptLoop() {
		while(true) {
			ServerSocket open = serverSocket;

			if(open == null || open.isClosed()) {
				return;
			}

			try {
				attach(open.accept());
			} catch (IOException e) {
				//Closing the station is the normal way out of this loop.
				if(serverSocket != null) {
					MainJam.LOGGER.warn("Station stopped accepting listeners", e);
				}

				return;
			}
		}
	}

	private static void attach(Socket client) throws IOException {
		if(peers.size() >= StationProtocol.MAX_MEMBERS) {
			client.close();
			return;
		}

		BufferedWriter out = new BufferedWriter(
				new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8));

		Thread reader = new Thread(() -> readLoop(client, out), "JamCraft-station-peer");
		reader.setDaemon(true);
		reader.start();
	}

	private static void readLoop(Socket client, BufferedWriter out) {
		//Not known until the listener says hello, which is the first thing it must send.
		String name = null;

		try (Reader in = new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8)) {
			while(true) {
				String line = StationProtocol.readLine(in, StationProtocol.MAX_LINE);

				if(line == null) {
					break;
				}

				if(line.isBlank()) {
					continue;
				}

				Message message = StationProtocol.decode(line);

				if(message == null) {
					MainJam.LOGGER.warn("A station listener sent something unreadable, dropping it");
					break;
				}

				if(name == null) {
					//Anything before a hello is refused: the station has no idea who sent it.
					if(!"hello".equals(message.type)) {
						break;
					}

					name = register(client, out, message.name);

					if(name == null) {
						break;
					}

					continue;
				}

				final String from = name;
				LOGIC.execute(() -> {
					if(station != null) {
						station.handle(from, message);
					}
				});
			}
		} catch (IOException e) {
			MainJam.LOGGER.debug("A station listener disconnected", e);
		} finally {
			final String left = name;

			if(left != null) {
				peers.remove(left);
				LOGIC.execute(() -> {
					if(station != null) {
						station.leave(left);
					}
				});
			}

			try {
				client.close();
			} catch (IOException e) {
				MainJam.LOGGER.debug("Could not close a station connection", e);
			}
		}
	}

	//Returns the accepted name, or null when the join was refused and the socket should go.
	private static String register(Socket client, BufferedWriter out, String requested) {
		String name = requested == null ? "" : requested.trim();

		if(name.isEmpty() || name.length() > 64 || peers.containsKey(name)) {
			write(out, StationProtocol.encode(error("That name is already tuned in, or is not usable.")));
			return null;
		}

		peers.put(name, new Peer(client, out));

		final String joining = name;
		LOGIC.execute(() -> {
			if(station == null || !station.join(joining)) {
				peers.remove(joining);
			}
		});

		return name;
	}

	//--- StationCore.Transport --------------------------------------------------------------

	private static void deliver(String listener, String json) {
		Peer peer = peers.get(listener);

		if(peer == null) {
			return;
		}

		//The host is its own listener, and does not talk to itself over a socket.
		if(peer.socket() == null) {
			StationClient.receive(json);
			return;
		}

		write(peer.out(), json);
	}

	private static void write(BufferedWriter out, String json) {
		if(out == null) {
			return;
		}

		try {
			out.write(json);
			out.write('\n');
			out.flush();
		} catch (IOException e) {
			MainJam.LOGGER.debug("A station listener stopped reading", e);
		}
	}

	private static void closeQuietly(Peer peer) {
		if(peer == null || peer.socket() == null) {
			return;
		}

		try {
			peer.socket().close();
		} catch (IOException e) {
			MainJam.LOGGER.debug("Could not close a station connection", e);
		}
	}

	private static Message error(String text) {
		Message message = Message.of("error");
		message.text = text;
		return message;
	}
}
