package com.faforever.iceadapter.util;

/** No free port could be found for a server the adapter has to open. */
public class NoFreePortException extends RuntimeException {
    public NoFreePortException(String message) {
        super(message);
    }
}
