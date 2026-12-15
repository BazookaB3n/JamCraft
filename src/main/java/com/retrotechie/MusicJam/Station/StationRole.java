package com.retrotechie.MusicJam.Station;

import java.util.Locale;

/**
 * What a listener is allowed to do in a radio station.
 *
 * <p>Checked on the server, never on the client. A client decides what buttons to grey out, but
 * a modified one can send whatever it likes, so the server is the only place the answer counts.
 */
public enum StationRole {

	/** Runs the station: everything a moderator can do, plus handing out roles and closing it. */
	OWNER,

	/** Can add songs to the queue and skip the current one. */
	MODERATOR,

	/** Listens. Can register one skip request per song, which is a signal, not a vote. */
	MEMBER;

	public boolean canQueue() {
		return this != MEMBER;
	}

	public boolean canSkip() {
		return this != MEMBER;
	}

	public boolean canManageRoles() {
		return this == OWNER;
	}

	public String display() {
		return name().toLowerCase(Locale.ROOT);
	}

	/** Parses a role typed by a player. Null when it is not one, so the caller can complain. */
	public static StationRole parse(String text) {
		for(StationRole role : values()) {
			if(role.name().equalsIgnoreCase(text)) {
				return role;
			}
		}

		return null;
	}
}
