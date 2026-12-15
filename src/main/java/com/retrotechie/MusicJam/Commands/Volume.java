package com.retrotechie.MusicJam.Commands;

import com.retrotechie.MusicJam.Utilities.Command;
import com.retrotechie.MusicJam.Utilities.CommandRegistry;
import com.retrotechie.resources.JamConfig;
import com.retrotechie.resources.MessageHelper;
import com.retrotechie.resources.SongManager;

import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;

public class Volume {
	public static void register(CommandRegistry registry) {
		Command volume = new Command("volume", "Changes the volume of the audio being played", (args) -> {
			if(args.length == 0) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Please enter the desired volume level!"));
				return;
			}

			int level;

			try {
				//Parsed as a double so "50.5" is accepted rather than rejected as non numeric.
				level = (int) Double.parseDouble(args[0]);
			} catch (NumberFormatException e) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Invalid Volume Arguments! Please enter a numeric value!"));
				return;
			}

			if(level < 0 || level > 100) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Invalid Volume Arguments! Please enter a number between 0-100!"));
				return;
			}

			SongManager.setVolume(level);
			//setVolume only updates the running game, so the command is what makes it stick.
			JamConfig.save();

			MessageHelper.sendChatMessage(Component.literal(ChatFormatting.DARK_AQUA + "Volume level has been adjusted! New volume level: " + ChatFormatting.BOLD + ChatFormatting.ITALIC + level));
		});
		registry.register(volume);
	}

}
