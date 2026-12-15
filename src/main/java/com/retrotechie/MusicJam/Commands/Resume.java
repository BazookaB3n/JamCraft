package com.retrotechie.MusicJam.Commands;

import com.retrotechie.MusicJam.Utilities.Command;
import com.retrotechie.MusicJam.Utilities.CommandRegistry;
import com.retrotechie.resources.MessageHelper;
import com.retrotechie.resources.SongManager;

import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;

public class Resume {
	public static void register(CommandRegistry registry) {
		Command resume = new Command("resume", "Resumes song playback", (args) -> {
			if(!SongManager.paused) {
				MessageHelper.sendChatMessage(Component.literal(ChatFormatting.AQUA + "Nothing is paused right now."));
				return;
			}

			MessageHelper.sendChatMessage(Component.literal(ChatFormatting.DARK_AQUA + "♫ Song resumed! ♫"));
			SongManager.resumeSong();
		});
		registry.register(resume);
	}
}