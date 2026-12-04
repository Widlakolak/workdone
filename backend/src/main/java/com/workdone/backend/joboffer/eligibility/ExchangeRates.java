package com.workdone.backend.joboffer.eligibility;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.Map;
import java.util.Objects;

/** Monetary units of the base currency for one unit of each listed currency. */
public record ExchangeRates(String source, LocalDate effectiveDate, String baseCurrency, Map<String, BigDecimal> rates) {
    public ExchangeRates {
        if (source == null || source.isBlank() || source.length() > 80 || effectiveDate == null
                || baseCurrency == null || !baseCurrency.equals(RemunerationParser.currency(baseCurrency))
                || rates == null || rates.size() > 200) throw new IllegalArgumentException("Invalid exchange rate snapshot");
        rates = Map.copyOf(rates);
        for (var entry : rates.entrySet()) {
            if (!entry.getKey().equals(RemunerationParser.currency(entry.getKey()))
                    || entry.getValue().signum() <= 0 || entry.getValue().scale() < 0 || entry.getValue().scale() > 12
                    || entry.getValue().precision() > 18 || entry.getKey().equals(baseCurrency)
                        && entry.getValue().compareTo(BigDecimal.ONE) != 0)
                throw new IllegalArgumentException("Invalid exchange rate");
        }
    }

    BigDecimal price(String currency) { return baseCurrency.equals(currency) ? BigDecimal.ONE : rates.get(currency); }

    BigDecimal convert(BigDecimal amount, String from, String to) {
        if (amount == null || Objects.equals(from, to)) return amount;
        return amount.multiply(price(from), MathContext.DECIMAL128).divide(price(to), MathContext.DECIMAL128);
    }
}
