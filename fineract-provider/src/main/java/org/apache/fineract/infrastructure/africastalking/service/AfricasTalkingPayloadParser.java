/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.infrastructure.africastalking.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;

public final class AfricasTalkingPayloadParser {

    private static final List<String> WHATSAPP_TEXT_FIELDS = List.of("message", "text", "body");

    private AfricasTalkingPayloadParser() {}

    public static Map<String, String> toMap(final String rawPayload) {
        if (StringUtils.isBlank(rawPayload)) {
            return Map.of();
        }
        final String trimmed = rawPayload.trim();
        if (trimmed.startsWith("{")) {
            return toMap(JsonParser.parseString(trimmed).getAsJsonObject());
        }
        if (trimmed.contains("=")) {
            return Arrays.stream(trimmed.split("&")).map(part -> part.split("=", 2)).filter(parts -> parts.length == 2)
                    .collect(Collectors.toMap(parts -> parts[0], parts -> parts[1], (left, right) -> right));
        }
        return Map.of("message", trimmed);
    }

    static Map<String, String> toWhatsAppInboundMap(final String rawPayload) {
        if (StringUtils.isBlank(rawPayload) || !rawPayload.trim().startsWith("{")) {
            final Map<String, String> values = toMap(rawPayload);
            final String message = firstNonBlank(values, "message", "text", "body");
            if (message == null || message.equals(values.get("message"))) {
                return values;
            }
            final Map<String, String> inboundValues = new HashMap<>(values);
            inboundValues.put("message", message);
            return inboundValues;
        }

        final JsonObject payload = JsonParser.parseString(rawPayload).getAsJsonObject();
        final Map<String, String> values = toMap(payload);
        values.put("message", readWhatsAppText(payload, 2));
        return values;
    }

    private static Map<String, String> toMap(final JsonObject payload) {
        return payload.entrySet().stream().filter(entry -> !entry.getValue().isJsonNull())
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> asString(entry.getValue())));
    }

    private static String readWhatsAppText(final JsonObject object, final int remainingDepth) {
        for (final String field : WHATSAPP_TEXT_FIELDS) {
            final JsonElement value = object.get(field);
            if (value == null) {
                continue;
            }
            if (value.isJsonPrimitive() && (value.getAsJsonPrimitive().isString() || value.getAsJsonPrimitive().isNumber())) {
                final String text = value.getAsString();
                if (StringUtils.isNotBlank(text)) {
                    return text;
                }
            } else if (remainingDepth > 0 && value.isJsonObject()) {
                final String text = readWhatsAppText(value.getAsJsonObject(), remainingDepth - 1);
                if (text != null) {
                    return text;
                }
            }
        }
        return null;
    }

    public static String firstNonBlank(final Map<String, String> values, final String... keys) {
        for (final String key : keys) {
            final String value = values.get(key);
            if (StringUtils.isNotBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private static String asString(final JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonPrimitive()) {
            return element.getAsString();
        }
        return element.toString();
    }
}
