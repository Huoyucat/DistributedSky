package io.github.huoyucat.distributedsky.common;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Set;

public final class JsonCodec {
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .setPrettyPrinting()
            .registerTypeAdapter(Instant.class,
                    (com.google.gson.JsonSerializer<Instant>) (value, type, context) ->
                            context.serialize(value.toString()))
            .registerTypeAdapter(Instant.class,
                    (com.google.gson.JsonDeserializer<Instant>) (json, type, context) -> {
                        try {
                            return Instant.parse(json.getAsString());
                        } catch (DateTimeParseException exception) {
                            throw new JsonParseException("Invalid ISO-8601 instant: " + json, exception);
                        }
                    })
            .create();

    private JsonCodec() {
    }

    public static <T> T readStrict(Path path, Class<T> type, Set<String> allowedFields)
            throws IOException, ProtocolException {
        JsonObject object = readObject(path);
        return decodeStrict(object, type, allowedFields, path.toString());
    }

    public static <T> T fromJsonStrict(byte[] value, Class<T> type, Set<String> allowedFields)
            throws ProtocolException {
        try (JsonReader reader = new JsonReader(new StringReader(
                new String(value, StandardCharsets.UTF_8)))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement element = JsonParser.parseReader(reader);
            if (!element.isJsonObject()) {
                throw new ProtocolException("Expected a JSON object in wire metadata");
            }
            return decodeStrict(element.getAsJsonObject(), type, allowedFields, "wire metadata");
        } catch (IOException | JsonParseException | IllegalStateException exception) {
            throw new ProtocolException("Invalid JSON in wire metadata: "
                    + exception.getMessage(), exception);
        }
    }

    private static <T> T decodeStrict(
            JsonObject object, Class<T> type, Set<String> allowedFields, String source)
            throws ProtocolException {
        Set<String> unknown = new java.util.HashSet<>(object.keySet());
        unknown.removeAll(allowedFields);
        if (!unknown.isEmpty()) {
            throw new ProtocolException("Unknown JSON fields in " + source + ": " + unknown);
        }
        try {
            T value = GSON.fromJson(object, type);
            if (value == null) {
                throw new ProtocolException("JSON document is null: " + source);
            }
            return value;
        } catch (RuntimeException exception) {
            throw new ProtocolException("Invalid JSON in " + source + ": "
                    + exception.getMessage(), exception);
        }
    }

    public static JsonObject readObject(Path path) throws IOException, ProtocolException {
        try (Reader input = Files.newBufferedReader(path, StandardCharsets.UTF_8);
             JsonReader reader = new JsonReader(input)) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement element = JsonParser.parseReader(reader);
            if (!element.isJsonObject()) {
                throw new ProtocolException("Expected a JSON object in " + path);
            }
            return element.getAsJsonObject();
        } catch (JsonParseException | IllegalStateException exception) {
            throw new ProtocolException("Invalid JSON in " + path + ": " + exception.getMessage(), exception);
        }
    }

    public static void write(Path path, Object value) throws IOException {
        AtomicFiles.writeString(path, GSON.toJson(value) + System.lineSeparator());
    }

    public static String toJson(Object value) {
        return GSON.toJson(value);
    }

    public static byte[] toJsonBytes(Object value) {
        return GSON.toJson(value).getBytes(StandardCharsets.UTF_8);
    }
}
