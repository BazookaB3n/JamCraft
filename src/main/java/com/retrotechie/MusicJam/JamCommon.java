package com.retrotechie.MusicJam;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.retrotechie.MusicJam.Station.StationPacket;
import com.retrotechie.MusicJam.Station.StationServer;

import net.fabricmc.api.ModInitializer;

/**
 * The half of JamCraft that exists on both sides of a connection.
 *
 * <p>This is what makes the optional server hosted transport work: drop the same jar into a
 * server's mods folder and its players can run stations through it, with no open ports and with
 * real names from the player list. A server that does not have it loses nothing - clients still
 * connect to each other directly.
 *
 * <p>Nothing here may touch a client class. This runs on dedicated servers, where
 * <code>net.minecraft.client</code> does not exist at all, so a stray import would be a crash on
 * startup rather than a compile error.
 */
public class JamCommon implements ModInitializer {

	//Its own logger rather than MainJam's. Touching MainJam from here would start loading the
	//client half of the mod on a dedicated server, which is the exact thing this class avoids.
	private static final Logger LOGGER = LoggerFactory.getLogger("JamCraft");

	@Override
	public void onInitialize() {
		//Both ends have to know the channel before a connection is made, whatever that side will
		//actually end up sending, so this is not optional on either.
		StationPacket.register();

		//Harmless on a client that never hosts anything: it only reacts to packets that arrive.
		StationServer.register();

		LOGGER.info("JamCraft server hosted radio stations ready.");
	}
}
