package com.retrotechie.MusicJam.Utilities;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * Collects the subcommands as they register themselves, so CommandManager can build the
 * Brigadier tree from one place instead of naming every command twice.
 */
public class CommandRegistry {
    private final Map<String, Command> commands = new HashMap<>();

    public void register(Command command) {
        commands.put(command.getName(), command);
    }

    public Collection<Command> getCommands() {
        return commands.values();
    }
}
