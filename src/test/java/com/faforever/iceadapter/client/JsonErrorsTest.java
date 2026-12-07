package com.faforever.iceadapter.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faforever.iceadapter.model.CandidatesMessage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonErrorsTest {

    private static final String SECRET = "gl8bf9dop2uhhgc37b0fi6ura";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void mismatchedValueNamesItsFieldButQuotesNoInput() {
        String msg = "{\"srcId\":\"" + SECRET + "\",\"destId\":1,\"password\":\"p\",\"ufrag\":\"u\",\"candidates\":[]}";
        JsonProcessingException e =
                assertThrows(JsonProcessingException.class, () -> objectMapper.readValue(msg, CandidatesMessage.class));
        // What the log used to get: Jackson quotes the value that does not fit
        assertTrue(e.getMessage().contains(SECRET), e.getMessage());

        assertEquals("InvalidFormatException at srcId (line 1, column 10)", JsonErrors.describe(e));
    }

    @Test
    void unreadableTokenIsNotQuoted() {
        String msg = "{\"password\":" + SECRET + "}";
        JsonProcessingException e =
                assertThrows(JsonProcessingException.class, () -> objectMapper.readValue(msg, CandidatesMessage.class));
        // What the log used to get: Jackson quotes the token it could not read
        assertTrue(e.getMessage().contains(SECRET), e.getMessage());

        String description = JsonErrors.describe(e);
        assertFalse(description.contains(SECRET), description);
        assertTrue(description.startsWith("JsonParseException (line 1, column "), description);
    }

    @Test
    void nestedFieldShowsItsPath() {
        String msg = "{\"srcId\":1,\"destId\":2,\"password\":\"p\",\"ufrag\":\"u\",\"candidates\":[{\"port\":\""
                + SECRET + "\"}]}";
        JsonProcessingException e =
                assertThrows(JsonProcessingException.class, () -> objectMapper.readValue(msg, CandidatesMessage.class));

        assertEquals("InvalidFormatException at candidates[0].port (line 1, column 72)", JsonErrors.describe(e));
    }

    @Test
    void findsTheJacksonErrorThatConvertValueWraps() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> objectMapper.convertValue(Map.of("srcId", SECRET), CandidatesMessage.class));
        assertTrue(e.getMessage().contains(SECRET));

        String description = JsonErrors.describe(JsonErrors.find(e).orElseThrow());
        assertEquals("InvalidFormatException at srcId", description);
    }

    @Test
    void findsNothingInOtherErrors() {
        assertTrue(JsonErrors.find(new IllegalStateException(new RuntimeException()))
                .isEmpty());
    }
}
