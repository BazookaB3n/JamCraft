package com.retrotechie.MusicJam.Station;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.retrotechie.MusicJam.Station.StationProtocol.Message;

import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Stations hosted by the game server, for servers that install JamCraft.
 *
 * <p>Entirely optional. The mod works on any server without this, by connecting players' clients
 * to each other directly ({@link StationHost}). This exists because a server that does have the
 * mod can do it better: nobody needs a reachable address or an open port, and names come from the
 * server's own player list rather than being self reported, so identity is real.
 *
 * <p>The rules are not repeated here. Each station is a {@link StationCore}, exactly as in the
 * direct transport, and this class only moves messages and tracks who is where.
 *
 * <p>Runs on the integrated server too, so hosting a world and opening it to LAN gives the same
 * thing with no separate software.
 */
public class StationServer {

	//Station by owner name, and every listener pointing at the station they are in.
	private static final Map<String, StationCore> stations = new HashMap<>();
	private static final Map<String, String> listeners = new HashMap<>();

	//Needed to turn a name back into a player to send to.
	private static MinecraftServer server;

	public static void register() {
		ServerPlayNetworking.registerGlobalReceiver(StationPacket.TYPE, (payload, context) -> {
			server = context.server();
			handle(context.player(), payload.json());
		});

		ServerPlayConnectionEvents.DISCONNECT.register((listener, minecraftServer) -> {
			server = minecraftServer;
			ServerPlayer player = listener.getPlayer();

			if(player != null) {
				part(player.getName().getString());
			}
		});
	}

	private static void handle(ServerPlayer player, String json) {
		Message message = StationProtocol.decode(json);

		if(message == null) {
			return;
		}

		String name = player.getName().getString();

		switch(message.type) {
			case "create" -> create(name);
			case "hello" -> join(name, message.target);
			case "leave" -> part(name);
			default -> {
				StationCore station = stationOf(name);

				//Everything else is a station decision, so the core makes it.
				if(station != null) {
					station.handle(name, message);
				}
			}
		}
	}

	private static void create(String owner) {
		if(listeners.containsKey(owner)) {
			say(owner, "error", "Leave your current station first.");
			return;
		}

		StationCore station = new StationCore(StationServer::deliver, owner);
		stations.put(owner, station);
		listeners.put(owner, owner);

		say(owner, "msg", "Station opened. Friends tune in with /jamcraft station tune " + owner);
		station.broadcast();
	}

	private static void join(String listener, String hostName) {
		if(listeners.containsKey(listener)) {
			say(listener, "error", "You are already in a station.");
			return;
		}

		StationCore station = hostName == null ? null : stations.get(hostName);

		if(station == null) {
			say(listener, "error", (hostName == null ? "That player" : hostName) + " is not running a station here.");
			return;
		}

		if(!station.join(listener)) {
			say(listener, "error", "That station would not take you.");
			return;
		}

		listeners.put(listener, station.ownerName());
	}

	private static void part(String listener) {
		String owner = listeners.remove(listener);

		if(owner == null) {
			return;
		}

		StationCore station = stations.get(owner);

		if(station == null) {
			return;
		}

		//The owner leaving is the station closing: there is nobody left to run it.
		if(owner.equals(listener)) {
			stations.remove(owner);

			for(String member : List.copyOf(listeners.keySet())) {
				if(owner.equals(listeners.get(member))) {
					listeners.remove(member);
				}
			}

			station.closing();
			return;
		}

		station.leave(listener);
	}

	private static StationCore stationOf(String listener) {
		String owner = listeners.get(listener);
		return owner == null ? null : stations.get(owner);
	}

	//--- StationCore.Transport -----------------------------------------------------------------

	private static void deliver(String listener, String json) {
		ServerPlayer player = server == null ? null : server.getPlayerList().getPlayerByName(listener);

		//Offline, or on a client without the mod, which cannot decode this and must not get it.
		if(player == null || !ServerPlayNetworking.canSend(player, StationPacket.TYPE)) {
			return;
		}

		ServerPlayNetworking.send(player, new StationPacket(json));
	}

	private static void say(String listener, String type, String text) {
		Message message = Message.of(type);
		message.text = text;
		deliver(listener, StationProtocol.encode(message));
	}
}
