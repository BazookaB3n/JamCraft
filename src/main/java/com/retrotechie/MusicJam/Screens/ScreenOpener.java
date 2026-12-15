package com.retrotechie.MusicJam.Screens;

import java.util.function.Supplier;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/**
 * Opens a screen on the next client tick, for commands that want to show one.
 *
 * <p>A command cannot open a screen directly. Running one from chat closes the chat screen
 * immediately afterwards, and that close would take the new screen with it.
 * <code>Minecraft.execute</code> is no help either: it only defers work when called from another
 * thread, and runs inline when called from the client thread, which is where commands run.
 * Waiting for the next tick is what puts the open safely after the chat screen has gone.
 */
public class ScreenOpener {

	//Built lazily, because the screen must be constructed on the tick that shows it, not when the
	//command ran: it reads playback and station state in its constructor.
	private static Supplier<Screen> pending;

	public static void request(Supplier<Screen> screen) {
		pending = screen;
	}

	/** Called every client tick from MainJam. */
	public static void openIfRequested(Minecraft client) {
		Supplier<Screen> next = pending;

		if(next == null) {
			return;
		}

		pending = null;
		client.gui.setScreen(next.get());
	}
}
