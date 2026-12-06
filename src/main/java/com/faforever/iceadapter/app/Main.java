package com.faforever.iceadapter.app;

import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.config.IceOptions;
import com.faforever.iceadapter.model.Version;
import com.faforever.iceadapter.util.NoFreePortException;
import java.util.concurrent.Callable;
import lombok.extern.slf4j.Slf4j;
import picocli.CommandLine;

/** Reads the command line and starts the adapter. */
@CommandLine.Command(
        name = "faf-ice-adapter",
        mixinStandardHelpOptions = true,
        usageHelpAutoWidth = true,
        description = "An ice (RFC 5245) based network bridge between FAF client and ForgedAlliance.exe")
@Slf4j
public class Main implements Callable<Integer> {

    @CommandLine.ArgGroup(exclusive = false)
    private IceOptions iceOptions;

    public static void main(String[] args) {
        // No System.exit with the result: the adapter keeps running on its own threads after call() returns.
        new CommandLine(new Main()).setUnmatchedArgumentsAllowed(true).execute(args);
    }

    @Override
    public Integer call() {
        log.info("Version: {}", Version.get());
        AdapterConfig config;
        try {
            config = AdapterConfig.from(iceOptions);
        } catch (NoFreePortException e) {
            log.error("{}, stopping the adapter", e.getMessage());
            System.exit(-1);
            return -1;
        }
        new IceAdapter(config).start();
        return 0;
    }
}
