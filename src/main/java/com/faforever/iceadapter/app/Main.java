package com.faforever.iceadapter.app;

import com.faforever.iceadapter.config.AdapterConfig;
import com.faforever.iceadapter.config.IceOptions;
import com.faforever.iceadapter.model.Version;
import com.faforever.iceadapter.util.NoFreePortException;
import com.faforever.iceadapter.util.ProcessUptime;
import java.util.concurrent.Callable;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.bridge.SLF4JBridgeHandler;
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
        // ice4j logs through java.util.logging; without this its lines go to stderr, which nobody keeps
        SLF4JBridgeHandler.removeHandlersForRootLogger();
        SLF4JBridgeHandler.install();

        log.info("Version: {}", Version.get());
        Runtime runtime = Runtime.getRuntime();
        log.info(
                "Java {} ({}) on {} {} ({}), {} CPUs, max heap {} MiB; the process started {} ms ago",
                Runtime.version(),
                System.getProperty("java.vendor"),
                System.getProperty("os.name"),
                System.getProperty("os.version"),
                System.getProperty("os.arch"),
                runtime.availableProcessors(),
                runtime.maxMemory() / (1024 * 1024),
                ProcessUptime.millis());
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
