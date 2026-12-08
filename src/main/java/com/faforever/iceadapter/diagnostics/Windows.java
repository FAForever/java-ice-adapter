package com.faforever.iceadapter.diagnostics;

import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import javax.imageio.ImageIO;

/** What the adapter's windows share: the FAF logo, from the jar rather than the web. */
final class Windows {
    private Windows() {}

    private static volatile BufferedImage logo;

    static BufferedImage logo() {
        if (logo == null) {
            try (InputStream in = Windows.class.getClassLoader().getResourceAsStream(TrayIcon.FAF_LOGO_FILE)) {
                if (in == null) {
                    throw new IllegalStateException(TrayIcon.FAF_LOGO_FILE + " is missing from the jar");
                }
                logo = ImageIO.read(in);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return logo;
    }

    /** The logo in the sizes title bars and task bars use. */
    static List<Image> icons() {
        BufferedImage image = logo();
        return List.of(16, 32, 64).stream()
                .map(size -> image.getScaledInstance(size, size, Image.SCALE_SMOOTH))
                .toList();
    }
}
