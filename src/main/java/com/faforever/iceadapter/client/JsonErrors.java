package com.faforever.iceadapter.client;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import java.util.Optional;

/**
 * Jackson errors as the logs may show them. Their messages quote the input: the token that could not be read, the
 * value that did not fit, and with {@code readValue(String)} the whole input. RPC params hold ICE passwords and TURN
 * credentials, and players post their logs in public bug reports, so the logs get the error's type, the field and
 * the position instead.
 */
final class JsonErrors {

    private JsonErrors() {}

    /** The Jackson error that {@code e} is or was caused by, if any. */
    static Optional<JsonProcessingException> find(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof JsonProcessingException jsonError) {
                return Optional.of(jsonError);
            }
        }
        return Optional.empty();
    }

    /** {@code e} without the input it quotes, e.g. {@code InvalidFormatException at srcId (line 1, column 10)}. */
    static String describe(JsonProcessingException e) {
        StringBuilder description = new StringBuilder(e.getClass().getSimpleName());
        if (e instanceof JsonMappingException mappingError
                && !mappingError.getPath().isEmpty()) {
            description.append(" at ");
            for (JsonMappingException.Reference reference : mappingError.getPath()) {
                if (reference.getFieldName() != null) {
                    if (description.charAt(description.length() - 1) != ' ') {
                        description.append('.');
                    }
                    description.append(reference.getFieldName());
                } else {
                    description.append('[').append(reference.getIndex()).append(']');
                }
            }
        }
        JsonLocation location = e.getLocation();
        if (location != null && location.getLineNr() > 0) {
            description
                    .append(" (line ")
                    .append(location.getLineNr())
                    .append(", column ")
                    .append(location.getColumnNr())
                    .append(')');
        }
        return description.toString();
    }
}
