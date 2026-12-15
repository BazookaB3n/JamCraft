package com.retrotechie.resources;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Prints to chat, hopping to the client thread first.
 *
 * <p>There are two channels, because the chat/GUI mode setting only silences one of them:
 *
 * <ul>
 * <li>{@link #sendChatMessage} is routine status chatter - now playing, paused, skipped, volume
 * changed. In GUI mode this is silenced and the radio screen is where that state is read from.</li>
 * <li>{@link #sendAlways} is for things with nowhere else to go: failures, and the answers to
 * commands that exist purely to print something.</li>
 * </ul>
 */
public class MessageHelper {

	public static void sendChatMessage(String message) {
		sendChatMessage(Component.literal(message));
	}

	/** Status chatter. Silenced in GUI mode. */
	public static void sendChatMessage(Component message) {
		if(JamConfig.get().guiMode) {
			return;
		}

		print(message);
	}

	/** Errors and direct command output, shown in both modes. */
	public static void sendAlways(Component message) {
		print(message);
	}

	private static void print(Component message) {
		Minecraft client = Minecraft.getInstance();
		//Streams and lookups report back from their own threads, chat is client thread only.
		client.execute(() -> client.gui.hud.chat.addClientSystemMessage(message));
	}
}
