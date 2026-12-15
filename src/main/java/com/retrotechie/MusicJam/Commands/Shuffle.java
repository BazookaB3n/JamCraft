package com.retrotechie.MusicJam.Commands;

import com.retrotechie.MusicJam.Utilities.Command;
import com.retrotechie.MusicJam.Utilities.CommandRegistry;
import com.retrotechie.resources.JamConfig;
import com.retrotechie.resources.MessageHelper;
import com.retrotechie.resources.SongManager;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

public class Shuffle {
	public static void register(CommandRegistry registry) {
		Command shuffle = new Command("shuffle", "Enables or Disables Shuffle Mode", (args) -> {
			//No argument toggles. "true" and "false" set it outright, which is what a macro or a
			//keybind wants. Anything else is a typo, and saying so beats silently doing nothing.
			if(args.length == 0) {
				SongManager.shuffle = !SongManager.shuffle;
			} else if(args[0].equalsIgnoreCase("true")) {
				SongManager.shuffle = true;
			} else if(args[0].equalsIgnoreCase("false")) {
				SongManager.shuffle = false;
			} else {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Use /jamcraft shuffle to toggle, or shuffle true/false to set it!"));
				return;
			}

			JamConfig.get().shuffle = SongManager.shuffle;
			JamConfig.save();

			MessageHelper.sendChatMessage(Component.literal(ChatFormatting.BLUE + "Shuffle is now " + (SongManager.shuffle ? "Enabled" : "Disabled") + "!"));
		});
		registry.register(shuffle);
	}
}
