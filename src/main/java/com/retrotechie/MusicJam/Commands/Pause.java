package com.retrotechie.MusicJam.Commands;

import com.retrotechie.MusicJam.Utilities.Command;
import com.retrotechie.MusicJam.Utilities.CommandRegistry;
import com.retrotechie.resources.MessageHelper;
import com.retrotechie.resources.SongManager;

import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;

public class Pause {
	public static void register(CommandRegistry registry) {
		Command pause = new Command("pause", "Pauses the song being played, unless it is already paused.", (args) -> {
			if(SongManager.paused) {
				MessageHelper.sendChatMessage(Component.literal(ChatFormatting.DARK_AQUA + "Already paused! Use /jamcraft resume to carry on."));
				return;
			}

			MessageHelper.sendChatMessage(Component.literal(ChatFormatting.AQUA + "♫ Song paused! ♫"));
			SongManager.pauseSong();
		});
		registry.register(pause);
	}
}