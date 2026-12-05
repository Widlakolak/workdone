package com.workdone.backend.joboffer.manual;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Component
public class ManualOfferJson {
    private final JsonMapper mapper = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(6).maxNumberLength(24)
                            .maxTokenCount(256).maxStringLength(24_000).build()).build())
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .build();

    public ManualOfferRequest readRequest(byte[] body) {
        try {
            var value = mapper.readValue(body, ManualOfferRequest.class);
            if (value == null) throw ManualOfferException.invalid("JSON");
            return value.normalize();
        } catch (IOException error) {
            throw ManualOfferException.invalid("JSON");
        }
    }

    public ManualOfferRequest readStored(String body) {
        try {
            return mapper.readValue(body, ManualOfferRequest.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Nie można odczytać szkicu importu.");
        }
    }

    public String write(ManualOfferRequest request) {
        try {
            return mapper.writeValueAsString(request);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Nie można zapisać szkicu importu.");
        }
    }

    public String key(ManualOfferRequest request) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(hash.digest(write(request).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 jest niedostępny.");
        }
    }
}
