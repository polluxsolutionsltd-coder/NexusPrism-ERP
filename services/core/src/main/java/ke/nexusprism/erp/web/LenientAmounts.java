package ke.nexusprism.erp.web;

import java.math.BigDecimal;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.exc.InvalidFormatException;
import tools.jackson.databind.module.SimpleModule;

/**
 * Accepts amounts typed the way people write them, such as {@code "13,136,040.65"} or
 * {@code "7 879 881"}: thousands separators and spaces are dropped before the number is read.
 */
@Configuration
public class LenientAmounts {

    @Bean
    SimpleModule lenientAmountsModule() {
        return new SimpleModule("lenient-amounts").addDeserializer(BigDecimal.class, new AmountDeserializer());
    }

    static final class AmountDeserializer extends ValueDeserializer<BigDecimal> {

        @Override
        public BigDecimal deserialize(JsonParser p, DeserializationContext ctxt) {
            if (p.currentToken() != JsonToken.VALUE_STRING) {
                return p.getDecimalValue();
            }
            String raw = p.getString();
            String cleaned = raw.replaceAll("[,\\s\\u00a0_]", "");
            if (cleaned.isEmpty()) {
                return null;
            }
            try {
                return new BigDecimal(cleaned);
            } catch (NumberFormatException e) {
                throw InvalidFormatException.from(p, "not a number", raw, BigDecimal.class);
            }
        }
    }
}
