package com.retrotechie.MusicJam.Commands;

import java.util.List;

import com.retrotechie.MusicJam.Screens.StationBrowseScreen;
import com.retrotechie.MusicJam.Station.StationClient;
import com.retrotechie.MusicJam.Station.StationDirectory;
import com.retrotechie.MusicJam.Station.StationProtocol;
import com.retrotechie.MusicJam.Station.StationRole;
import com.retrotechie.MusicJam.Utilities.Command;
import com.retrotechie.MusicJam.Utilities.CommandRegistry;
import com.retrotechie.resources.JamConfig;
import com.retrotechie.resources.MessageHelper;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;

/**
 * <code>/jamcraft station ...</code>: making, joining and running a shared radio station.
 *
 * <p><b>host</b> and <b>join</b> go through the relay, because that is the route that works from
 * anywhere: both ends dial out, so nobody has to forward a port or know anybody's address. The
 * other two transports are still here for the cases they are better at - <b>local</b> connects
 * players straight to each other with no relay in the middle, and <b>create</b>/<b>tune</b> use the
 * game server when it has JamCraft installed.
 *
 * <p>Almost nothing here decides anything. Every subcommand turns into a message to whoever is
 * hosting, and the host accepts or refuses it, so a role check written on this side would only be a
 * hint. The replies for a refused action come from the host.
 */
public class Station {

	public static void register(CommandRegistry registry) {
		Command station = new Command("station", "Shared radio. Try: station host|join <code>|browse|leave|members", (args) -> {
			if(args.length == 0) {
				status();
				return;
			}

			switch(args[0].toLowerCase()) {
				//Through the relay: the default, because it needs nothing of anybody's network.
				case "host" -> host(args);
				case "join" -> join(args);
				case "browse", "list", "stations" -> browse();
				case "public" -> StationClient.setListed(true);
				case "private" -> StationClient.setListed(false);

				//Straight between clients: no relay, but the host has to be reachable.
				case "local" -> local(args);

				//Through the game server: no addresses, but only where the server has the mod.
				case "create" -> StationClient.createServerStation();
				case "tune" -> tune(args);

				//What the relay route was called before it became the default. Kept working.
				case "relay" -> relay(args);

				case "leave", "close" -> StationClient.leaveStation();
				case "members" -> members();
				case "role" -> role(args);
				default -> MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
						+ "Try station host [public], join <code>, browse, public, private, leave, members,"
						+ " role <player> <moderator|member>, or local host|join."));
			}
		});

		registry.register(station);
	}

	//--- the relay, which is what "host" and "join" now mean ---------------------------------------

	private static void host(String[] args) {
		//Private unless asked, because a public station publishes its code and the code is the key
		//that keeps the relay out of it. See StationDirectory.
		boolean listed = args.length >= 2 && args[1].equalsIgnoreCase("public");

		if(args.length >= 2 && !listed && !args[1].equalsIgnoreCase("private")) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
					+ "Try /jamcraft station host, or host public to put it in the station list."
					+ " To open one on this machine instead, use station local host."));
			return;
		}

		StationClient.hostRelay(listed);
	}

	private static void join(String[] args) {
		if(args.length < 2) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
					+ "Which station? Try /jamcraft station join <code>, or browse to see the public ones."));
			return;
		}

		StationClient.joinRelay(args[1]);
	}

	/** The public station list: a screen in GUI mode, chat in chat mode, same list either way. */
	private static void browse() {
		if(JamConfig.get().guiMode) {
			StationBrowseScreen.request();
			return;
		}

		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "Asking the relay..."));

		StationDirectory.fetch((stations, error) -> {
			if(error != null) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + error));
				return;
			}

			if(stations.isEmpty()) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY
						+ "No public stations right now. Open one with " + ChatFormatting.DARK_AQUA
						+ "/jamcraft station host public"));
				return;
			}

			MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "=== " + ChatFormatting.DARK_AQUA
					+ "Public stations" + ChatFormatting.GRAY + " ==="));

			for(StationDirectory.Entry entry : stations) {
				String playing = entry.playing.isBlank() ? "nothing on air" : entry.playing;

				//Clicking tunes in, which saves typing a sixteen character code by hand.
				MessageHelper.sendAlways(Component
						.literal(ChatFormatting.DARK_AQUA + entry.title() + ChatFormatting.GRAY + " - "
								+ ChatFormatting.WHITE + playing + ChatFormatting.GRAY
								+ " (" + entry.listeners + " listening)")
						.withStyle(style -> style
								.withClickEvent(new ClickEvent.RunCommand("/jamcraft station join " + entry.code))));
			}

			MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "Click one, or run "
					+ ChatFormatting.DARK_AQUA + "/jamcraft station join <code>"));
		});
	}

	//--- straight between clients ----------------------------------------------------------------

	private static void local(String[] args) {
		if(args.length < 2) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
					+ "Try /jamcraft station local host [port], or local join <address>."));
			return;
		}

		switch(args[1].toLowerCase()) {
			case "host", "open" -> localHost(args);
			case "join", "connect" -> localJoin(args);
			default -> MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
					+ "Try /jamcraft station local host [port], or local join <address>."));
		}
	}

	private static void localHost(String[] args) {
		int port = StationProtocol.DEFAULT_PORT;

		if(args.length >= 3) {
			try {
				port = Integer.parseInt(args[2]);
			} catch (NumberFormatException e) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "That port is not a number."));
				return;
			}

			if(port < 1024 || port > 65535) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Pick a port between 1024 and 65535."));
				return;
			}
		}

		StationClient.hostStation(port);
	}

	private static void localJoin(String[] args) {
		if(args.length < 3) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
					+ "Where? Try /jamcraft station local join <address>, for example 192.168.1.20"));
			return;
		}

		StationClient.joinStation(args[2]);
	}

	//--- the game server -------------------------------------------------------------------------

	private static void tune(String[] args) {
		if(args.length < 2) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
					+ "Whose station? Try /jamcraft station tune <player>"));
			return;
		}

		StationClient.tuneServerStation(args[1]);
	}

	//The old spelling of host and join, from before the relay became the default route.
	private static void relay(String[] args) {
		if(args.length < 2) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
					+ "That is the default now: just /jamcraft station host, or join <code>."));
			return;
		}

		//Shift the words along by one so "relay host public" reads exactly as "host public" does.
		String[] shifted = new String[args.length - 1];
		System.arraycopy(args, 1, shifted, 0, shifted.length);

		switch(shifted[0].toLowerCase()) {
			case "host" -> host(shifted);
			case "join" -> join(shifted);
			default -> MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
					+ "That is the default now: just /jamcraft station host, or join <code>."));
		}
	}

	private static void role(String[] args) {
		if(args.length < 3) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Try /jamcraft station role <player> <moderator|member>"));
			return;
		}

		//Checked again by the host, which is the check that counts. This one only saves a
		//pointless round trip on an obvious typo.
		if(StationRole.parse(args[2]) == null) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Roles are moderator and member."));
			return;
		}

		StationProtocol.Message message = StationProtocol.Message.of("role");
		message.target = args[1];
		message.role = args[2];
		StationClient.send(message);
	}

	private static void status() {
		if(!StationClient.isActive()) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "Not tuned in to a station."));

			if(JamConfig.get().relayUrl.isBlank()) {
				//Nothing below applies without one, so say that before listing things that will not
				//work.
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
						+ "No relay is set, so the usual host and join are off. Put it back with "
						+ ChatFormatting.DARK_AQUA + "/jamcraft config relay default"));
			} else {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_AQUA + "/jamcraft station host"
						+ ChatFormatting.GRAY + " opens one and gives you a code to share, "
						+ ChatFormatting.DARK_AQUA + "/jamcraft station join <code>"
						+ ChatFormatting.GRAY + " tunes in to somebody else's."));
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_AQUA + "/jamcraft station browse"
						+ ChatFormatting.GRAY + " lists the public ones. Add " + ChatFormatting.DARK_AQUA + "public"
						+ ChatFormatting.GRAY + " to host to put yours on that list."));
				MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY
						+ "Those go through a relay that cannot read them, so they work on any server and need no ports."));
			}

			//Still here, and still the right answer when the relay is down or the players are on
			//the same network.
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_AQUA + "/jamcraft station local host"
					+ ChatFormatting.GRAY + " and " + ChatFormatting.DARK_AQUA + "local join <address>"
					+ ChatFormatting.GRAY + " connect players directly, with no relay in the middle."));

			//The nicer route, when it is available: no ports, and real names from the server.
			if(StationClient.serverSupported()) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "This server has JamCraft, so "
						+ ChatFormatting.DARK_AQUA + "/jamcraft station create" + ChatFormatting.GRAY + " and "
						+ ChatFormatting.DARK_AQUA + "/jamcraft station tune <player>" + ChatFormatting.GRAY
						+ " work too, with no address needed."));
			}

			return;
		}

		StationRole role = StationClient.role();

		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "=== " + ChatFormatting.DARK_AQUA
				+ StationClient.hostName() + "'s station" + ChatFormatting.GRAY + " ==="));
		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "You are: " + ChatFormatting.WHITE + role.display()));

		String playing = StationClient.nowPlaying();
		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "On air: " + ChatFormatting.WHITE
				+ (playing.isBlank() ? "nothing" : playing)));

		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "Queued: " + ChatFormatting.WHITE + StationClient.queue().size()
				+ ChatFormatting.GRAY + "   Listeners: " + ChatFormatting.WHITE + StationClient.members().size()
				+ ChatFormatting.GRAY + "   Skip requests: " + ChatFormatting.WHITE + StationClient.skipRequests()));

		if(StationClient.isRelayHost()) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "Listed publicly: "
					+ ChatFormatting.WHITE + (StationClient.isListed() ? "yes" : "no")
					+ ChatFormatting.GRAY + "   change with " + ChatFormatting.DARK_AQUA + "/jamcraft station public|private"));
		}

		if(role.canQueue()) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "Queue songs with "
					+ ChatFormatting.DARK_AQUA + "/jamcraft play <link>" + ChatFormatting.GRAY + ", skip with "
					+ ChatFormatting.DARK_AQUA + "/jamcraft skip"));
		} else {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "You can ask to skip once per song with "
					+ ChatFormatting.DARK_AQUA + "/jamcraft skip"));
		}
	}

	private static void members() {
		if(!StationClient.isActive()) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "You are not in a station."));
			return;
		}

		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "=== " + ChatFormatting.DARK_AQUA + "Listeners" + ChatFormatting.GRAY + " ==="));

		//Each entry arrives as "name:role" from the host, see StationHost.broadcast.
		List<String> listeners = StationClient.members();

		for(String entry : listeners) {
			int split = entry.lastIndexOf(':');
			String name = split < 0 ? entry : entry.substring(0, split);
			String role = split < 0 ? "member" : entry.substring(split + 1);

			MessageHelper.sendAlways(Component.literal(ChatFormatting.WHITE + name + ChatFormatting.GRAY + " - " + role));
		}
	}
}
