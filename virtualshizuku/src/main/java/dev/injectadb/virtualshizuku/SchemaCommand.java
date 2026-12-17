package dev.injectadb.virtualshizuku;

import dev.injectadb.api.Capability;
import dev.injectadb.api.ShellCommandHandler;

/**
 * Base class for command families that use {@link CommandSchema}. Handlers
 * register subcommand nodes and service calls; the schema owns option
 * validation and unknown-subcommand errors.
 */
public abstract class SchemaCommand implements VirtualCommand {
    private final CommandSchema schema;

    protected SchemaCommand(CommandSchema schema) {
        this.schema = schema;
    }

    @Override public String name() {
        return schema.name();
    }

    @Override public Capability capability(CommandContext context) {
        return schema.capability(context);
    }

    @Override public ShellCommandHandler.ShellResult execute(CommandContext context) {
        return schema.execute(context);
    }
}
