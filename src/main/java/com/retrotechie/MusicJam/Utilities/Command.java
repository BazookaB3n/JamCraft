package com.retrotechie.MusicJam.Utilities;

import java.util.function.Consumer;

/**
 * One subcommand of /jamcraft, for example the "play" in "/jamcraft play <url>".
 *
 * The args handed to the action start at the first real argument, so "/jamcraft volume 50"
 * arrives as {"50"}. CommandManager turns each of these into a Brigadier node.
 */
public class Command {
    private final String name;
    private final String description;
    private final Consumer<String[]> action;

    public Command(String name, String description, Consumer<String[]> action) {
        this.name = name;
        this.description = description;
        this.action = action;
    }

    public void execute(String[] args) {
        action.accept(args);
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
    	return description;
    }
}
