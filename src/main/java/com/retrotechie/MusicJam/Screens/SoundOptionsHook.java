package com.retrotechie.MusicJam.Screens;

import java.util.List;

import com.retrotechie.MusicJam.MainJam;

import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.OptionsList;
import net.minecraft.client.gui.screens.options.SoundOptionsScreen;
import net.minecraft.sounds.SoundSource;

/**
 * Adds the JamCraft volume slider to Options &gt; Music &amp; Sounds, in with the other volumes.
 *
 * <p>This is deliberately NOT affected by the chat/GUI mode setting: the slider stays available
 * whichever mode the player is in.
 */
public class SoundOptionsHook {

	//Overwritten by OptionsList.addBig, which forces every big row to the full list width. Passed
	//only because AbstractSliderButton needs some size to be constructed.
	private static final int PLACEHOLDER_WIDTH = 310;
	private static final int ROW_HEIGHT = 20;

	/**
	 * The row this class last added, so it can be taken out again before adding another.
	 *
	 * <p>Only ever one options screen is open, so one reference is enough. It is compared by
	 * identity against the live list, so a stale one from a previous screen simply does not match.
	 */
	private static OptionsList.AbstractEntry ourRow;

	public static void register() {
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if(!(screen instanceof SoundOptionsScreen sound)) {
				return;
			}

			//Reaching "list" and "children" needs the access widener entries.
			List<OptionsList.AbstractEntry> entries = sound.list.children;

			//AFTER_INIT fires on resize as well as on first open - Fabric's screen mixin injects
			//into Screen.resize too - and a resize does NOT rebuild the options list, because
			//Screen.resize only calls repositionElements(). So the row added when the screen
			//first opened is still in the list, and adding another would stack up one more slider
			//per resize. Taking ours out first makes this idempotent either way.
			if(ourRow != null) {
				entries.remove(ourRow);
			}

			sound.list.addBig(new JamVolumeSlider(0, 0, PLACEHOLDER_WIDTH, ROW_HEIGHT));
			ourRow = entries.get(entries.size() - 1);

			placeWithTheVolumes(entries, client.options);
		});
	}

	/**
	 * Moves the row that was just appended up to sit directly after the last vanilla volume
	 * slider.
	 *
	 * <p>Left at the end it lands underneath the audio device selector and the subtitle and music
	 * frequency toggles, which reads as though it belongs to them rather than to the volumes.
	 * There is no insert-at-index on the list (<code>addEntry</code>'s int argument is a row
	 * height, not a position) and <code>children()</code> only returns a read-only view, so the
	 * entry is appended normally and then moved within the backing list. Order is the only thing
	 * that changes: rows are positioned at render time, from their index.
	 */
	private static void placeWithTheVolumes(List<OptionsList.AbstractEntry> entries, Options options) {
		int last = entries.size() - 1;
		int target = afterVolumeSliders(entries, options);

		//Fallback: sit directly above the audio device row, which is what follows the volumes.
		if(target < 0) {
			target = indexOf(entries, options.soundDevice());
		}

		//Nothing recognisable to sit behind, so leave it where addBig put it. Logged rather than
		//ignored, because the symptom (a slider in the wrong place) looks like nothing happened.
		if(target < 0 || target >= last) {
			MainJam.LOGGER.warn("Could not place the JamCraft volume slider with the other volumes"
					+ " (target={}, rows={}), leaving it at the end of the list.", target, entries.size());
			return;
		}

		entries.add(target, entries.remove(last));
	}

	/**
	 * The index just past the last row holding a vanilla volume slider, or -1 if there are none.
	 *
	 * <p>Found by asking each row whether it holds one of the sound source options rather than by
	 * counting rows, so it still lands in the right place if Mojang adds, removes or reorders a
	 * sound category.
	 */
	private static int afterVolumeSliders(List<OptionsList.AbstractEntry> entries, Options options) {
		int last = -1;

		for(int index = 0; index < entries.size(); index++) {
			if(!(entries.get(index) instanceof OptionsList.Entry entry)) {
				continue;
			}

			for(SoundSource source : SoundSource.values()) {
				//Options caches one instance per source, so this matches by identity.
				if(entry.findOption(options.getSoundSourceOptionInstance(source)) != null) {
					last = index;
					break;
				}
			}
		}

		return last < 0 ? -1 : last + 1;
	}

	//The row holding one particular option, or -1. Used as a fallback anchor.
	private static int indexOf(List<OptionsList.AbstractEntry> entries, OptionInstance<?> option) {
		for(int index = 0; index < entries.size(); index++) {
			if(entries.get(index) instanceof OptionsList.Entry entry && entry.findOption(option) != null) {
				return index;
			}
		}

		return -1;
	}
}
