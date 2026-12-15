package com.retrotechie.MusicJam.Station;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.retrotechie.MusicJam.Station.StationProtocol.Message;

/**
 * One radio station's rules, with no idea how its messages travel.
 *
 * <p>JamCraft can carry a station two ways - directly between players' clients over a socket, or
 * through a game server that also has the mod - and the rules are identical either way. They live
 * here once so the two transports cannot drift apart, and so that a permission decision is made in
 * exactly one place.
 *
 * <p>Nothing in this class may touch Minecraft. It runs inside a game client hosting a station and
 * inside a dedicated server with no client classes at all, so a stray import either way would be a
 * crash on somebody's machine.
 *
 * <p><b>Not thread safe.</b> Each owner gives it a single thread: {@link StationHost} has an
 * executor, {@link StationServer} uses the server thread.
 */
public class StationCore {

	/** How a station reaches one of its listeners. Names are the only identity this class has. */
	public interface Transport {
		void send(String listener, String json);
	}

	private final Transport transport;
	private final String ownerName;

	//Insertion ordered so the listener list stays stable between messages rather than shuffling.
	private final Map<String, StationRole> roles = new LinkedHashMap<>();
	private final Deque<Track> queue = new ArrayDeque<>();
	private final Set<String> skipRequests = new LinkedHashSet<>();

	private Track playing;
	private long startedAt;

	private record Track(String url, String title, int duration) { }

	public StationCore(Transport transport, String ownerName) {
		this.transport = transport;
		this.ownerName = ownerName;
		roles.put(ownerName, StationRole.OWNER);
	}

	public String ownerName() {
		return ownerName;
	}

	public boolean isEmpty() {
		return roles.isEmpty();
	}

	public boolean has(String listener) {
		return roles.containsKey(listener);
	}

	/**
	 * Adds a listener.
	 *
	 * <p>Returns false when the name is taken, which the caller should treat as a refused join.
	 * Names are the whole of identity here, so two listeners cannot share one.
	 */
	public boolean join(String listener) {
		if(listener == null || listener.isBlank() || roles.containsKey(listener)) {
			return false;
		}

		roles.put(listener, StationRole.MEMBER);
		announce(listener + " tuned in.");
		broadcast();
		return true;
	}

	public void leave(String listener) {
		if(roles.remove(listener) == null) {
			return;
		}

		skipRequests.remove(listener);
		announce(listener + " tuned out.");
		broadcast();
	}

	/** One message from a listener. Everything it might ask for is checked here. */
	public void handle(String from, Message message) {
		if(from == null || message == null || message.type == null) {
			return;
		}

		switch(message.type) {
			case "queue" -> queue(from, message.url, message.title, message.duration);
			case "skip" -> skip(from);
			case "requestSkip" -> requestSkip(from);
			case "role" -> setRole(from, message.target, message.role);
			case "ended" -> ended(from, message.url);
			case "sync" -> sendState(from);
			default -> { /* Unknown messages are ignored: a newer client may send more than this one knows. */ }
		}
	}

	private void queue(String from, String url, String title, int duration) {
		if(!allowed(from, StationRole::canQueue, "queue songs")) {
			return;
		}

		//The checks that must never be skipped. A link queued here is handed to yt-dlp on every
		//listener's machine: isSafeUrl stops it being read as an option, and the source list keeps
		//it on known music sites. Each listener checks both again, so this is the courtesy of an
		//early answer rather than the protection itself.
		if(!StationProtocol.isSafeUrl(url)) {
			reject(from, "That does not look like a link.");
			return;
		}

		if(!StationProtocol.isStationSource(url)) {
			reject(from, "Stations only play from known music sites, and " + StationProtocol.hostOf(url)
					+ " is not one of them. Play it for yourself with /jamcraft play instead.");
			return;
		}

		if(queue.size() >= StationProtocol.MAX_QUEUE) {
			reject(from, "The station queue is full.");
			return;
		}

		String name = clean(title).isEmpty() ? url : clean(title);
		Track track = new Track(url, name, Math.max(0, duration));

		//An idle station starts straight away, otherwise it lines up behind what is on.
		if(playing == null) {
			announce(from + " put on " + track.title());
			start(track);
		} else {
			queue.addLast(track);
			announce(from + " queued " + track.title());
			broadcast();
		}
	}

	private void skip(String from) {
		if(!allowed(from, StationRole::canSkip, "skip songs")) {
			return;
		}

		if(playing == null) {
			reject(from, "Nothing is playing.");
			return;
		}

		announce(from + " skipped " + playing.title());
		advance();
	}

	/**
	 * A member asking for the current song to go.
	 *
	 * <p>This never skips anything by itself. It is a popularity signal for the people who can act
	 * on it, which is exactly why it is one per listener per song: uncapped, the number would
	 * measure how determined one person is rather than how many want the song gone.
	 */
	private void requestSkip(String from) {
		if(!roles.containsKey(from)) {
			return;
		}

		if(playing == null) {
			reject(from, "Nothing is playing.");
			return;
		}

		if(!skipRequests.add(from)) {
			reject(from, "You have already asked to skip this song.");
			return;
		}

		String tally = skipRequests.size() + " of " + roles.size();
		reject(from, "Skip requested. " + tally + " want this one gone.");

		//Only the people who could do something about it are told.
		for(Map.Entry<String, StationRole> entry : roles.entrySet()) {
			if(entry.getValue().canSkip()) {
				say(entry.getKey(), "msg", from + " asked to skip " + playing.title() + " (" + tally + ")");
			}
		}

		broadcast();
	}

	private void setRole(String from, String target, String roleName) {
		if(!allowed(from, StationRole::canManageRoles, "hand out roles")) {
			return;
		}

		StationRole role = StationRole.parse(roleName);

		if(role == null || role == StationRole.OWNER) {
			//Handing over ownership is deliberately not supported.
			reject(from, "Use moderator or member.");
			return;
		}

		String name = clean(target);

		if(!roles.containsKey(name)) {
			reject(from, name + " is not tuned in.");
			return;
		}

		if(name.equals(ownerName)) {
			reject(from, "You cannot change your own role.");
			return;
		}

		roles.put(name, role);
		announce(name + " is now a " + role.display() + ".");
		broadcast();
	}

	/** The owner's client saying the song it was playing has finished. */
	private void ended(String from, String url) {
		//Only the owner drives this, and only for the song actually on, so a late report about
		//something already skipped cannot advance the queue twice.
		if(roles.get(from) != StationRole.OWNER || playing == null || !playing.url().equals(url)) {
			return;
		}

		advance();
	}

	private void advance() {
		Track next = queue.pollFirst();

		if(next == null) {
			playing = null;
			skipRequests.clear();
			broadcast();
			return;
		}

		start(next);
	}

	private void start(Track track) {
		playing = track;
		startedAt = System.currentTimeMillis();
		//A new song is a fresh count, or the old one would carry over and mean nothing.
		skipRequests.clear();
		broadcast();
	}

	private interface RoleCheck {
		boolean test(StationRole role);
	}

	private boolean allowed(String from, RoleCheck check, String what) {
		StationRole role = roles.get(from);

		if(role == null || !check.test(role)) {
			//Says what to do about it, because "no" on its own leaves a listener guessing whether
			//they did something wrong or simply lack the role.
			reject(from, "You do not have permission to " + what + " here."
					+ " Ask " + ownerName + " to make you a moderator.");
			return false;
		}

		return true;
	}

	//--- telling listeners ---------------------------------------------------------------------

	/** Sends the whole station to everyone. Deltas would only be something else to get wrong. */
	public void broadcast() {
		for(String listener : roles.keySet()) {
			sendState(listener);
		}
	}

	private void sendState(String listener) {
		StationRole role = roles.get(listener);

		if(role == null) {
			return;
		}

		List<String> queueTitles = new ArrayList<>();
		for(Track track : queue) {
			queueTitles.add(track.title());
		}

		List<String> memberList = new ArrayList<>();
		for(Map.Entry<String, StationRole> entry : roles.entrySet()) {
			memberList.add(entry.getKey() + ":" + entry.getValue().display());
		}

		Message state = Message.of("state");
		state.host = ownerName;
		state.role = role.display();
		state.url = playing == null ? "" : playing.url();
		state.title = playing == null ? "" : playing.title();
		state.duration = playing == null ? 0 : playing.duration();
		state.elapsed = playing == null ? 0 : (int) ((System.currentTimeMillis() - startedAt) / 1000L);
		state.queue = queueTitles;
		state.members = memberList;
		state.skipRequests = skipRequests.size();

		transport.send(listener, StationProtocol.encode(state));
	}

	/** Tells every listener the station has gone. */
	public void closing() {
		announce("The station has closed.");

		for(String listener : roles.keySet()) {
			transport.send(listener, StationProtocol.encode(text("closed", "")));
		}

		roles.clear();
		queue.clear();
		skipRequests.clear();
		playing = null;
	}

	private void announce(String what) {
		for(String listener : roles.keySet()) {
			say(listener, "msg", what);
		}
	}

	private void reject(String listener, String why) {
		say(listener, "error", why);
	}

	private void say(String listener, String type, String body) {
		transport.send(listener, StationProtocol.encode(text(type, body)));
	}

	private static Message text(String type, String body) {
		Message message = Message.of(type);
		message.text = body;
		return message;
	}

	//Names and titles come off the wire, so they are trimmed and bounded before being shown.
	private static String clean(String value) {
		if(value == null) {
			return "";
		}

		String trimmed = value.trim();
		return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
	}
}
