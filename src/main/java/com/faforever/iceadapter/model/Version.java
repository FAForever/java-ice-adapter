package com.faforever.iceadapter.model;

import java.util.Optional;

/** The adapter's version, from the jar's manifest; "SNAPSHOT" when it runs from the build directory. */
public final class Version {
    private static final String VERSION = Optional.ofNullable(
                    Version.class.getPackage().getImplementationVersion())
            .orElse("SNAPSHOT");

    private Version() {}

    public static String get() {
        return VERSION;
    }
}
