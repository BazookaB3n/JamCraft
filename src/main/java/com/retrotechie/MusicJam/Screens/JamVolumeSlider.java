package com.retrotechie.MusicJam.Screens;

import com.retrotechie.resources.JamConfig;
import com.retrotechie.resources.SongManager;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * The JamCraft volume control, shared by the radio screen and Options &gt; Music &amp; Sounds so
 * both always agree on the current level.
 *
 * <p>Minecraft's sliders work in 0 to 1, while the config file and the <code>/jamcraft volume</code>
 * command work in whole percent, so this is where the two meet.
 */
public final class JamVolumeSlider extends AbstractSliderButton {

	public JamVolumeSlider(int x, int y, int width, int height) {
		//Starting position comes from the live value, so reopening a screen never resets it.
		super(x, y, width, height, Component.empty(), SongManager.getVolume() / 100.0D);
		refresh();
	}

	@Override
	protected void updateMessage() {
		setMessage(Component.literal("JamCraft Volume: " + percent() + "%"));
	}

	@Override
	protected void applyValue() {
		//Runs on every frame of a drag, so it only adjusts the live channel. Saving is deferred to
		//the end of the interaction below, otherwise one drag would write the config file hundreds
		//of times.
		SongManager.setVolume(percent());
	}

	@Override
	public void onRelease(MouseButtonEvent event) {
		super.onRelease(event);
		JamConfig.save();
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		boolean changed = super.keyPressed(event);

		//Arrow keys move the slider without ever releasing a mouse button, so they need saving too.
		if(changed) {
			JamConfig.save();
		}

		return changed;
	}

	//Puts the handle where the real volume is. Called from the constructor because a slider is
	//rebuilt every time its screen opens or is resized.
	private void refresh() {
		setValue(SongManager.getVolume() / 100.0D);
		updateMessage();
	}

	private int percent() {
		return (int) Math.round(value * 100.0D);
	}
}
