package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.enums.TicketType;
import cz.fit.cvut.seatlock.dto.PriceZoneRequest;
import cz.fit.cvut.seatlock.exception.EventPricingException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class EventPricingValuesTest {
    private PriceZoneRequest zone(String amount) { return new PriceZoneRequest(TicketType.STANDARD, null, List.of(UUID.randomUUID()), amount); }

    @Test void exactInputKeepsEveryDigitAndLegacyInputsRemainCompatible() {
        assertThat(zone("500.123456789012345678901234567890").amount()).isEqualByComparingTo("500.123456789012345678901234567890");
        assertThat(new PriceZoneRequest(TicketType.STANDARD, 500.0, List.of(UUID.randomUUID())).amount()).isEqualByComparingTo("500");
        assertThat(new PriceZoneRequest(TicketType.STANDARD, 500.0, List.of(UUID.randomUUID()), "500.000").amount()).isEqualByComparingTo("500");
        assertThat(zone("0.0001").amount()).isEqualByComparingTo("0.0001");
    }

    @ParameterizedTest @NullSource @ValueSource(strings = {"", "0", "0.00", "-1", "+1", "NaN", "Infinity", "1e2", "1,20", " 1", "1 ", ".5", "1."})
    void rejectsMissingNonPositiveAndMalformedExactPrices(String amount) {
        assertThatThrownBy(() -> zone(amount).amount()).isInstanceOfSatisfying(EventPricingException.class,
                e -> assertThat(e.getCode()).isEqualTo("INVALID_PRICE"));
    }

    @Test void rejectsConflictingPriceFieldsAndNonFiniteLegacyPrices() {
        assertThatThrownBy(() -> new PriceZoneRequest(TicketType.STANDARD, 500.0, List.of(UUID.randomUUID()), "500.01").amount())
                .isInstanceOfSatisfying(EventPricingException.class, e -> assertThat(e.getCode()).isEqualTo("PRICE_FIELDS_CONFLICT"));
        for (double invalid : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThatThrownBy(() -> new PriceZoneRequest(TicketType.STANDARD, invalid, List.of(UUID.randomUUID())).amount())
                    .isInstanceOf(EventPricingException.class);
        }
    }

    @Test void rejectsPostgresNumericOverflowBeforeAnyDatabaseWrite() {
        assertThatThrownBy(() -> zone("1" + "0".repeat(131072)).amount()).isInstanceOf(EventPricingException.class);
        assertThatThrownBy(() -> zone("0." + "0".repeat(16383) + "1").amount()).isInstanceOf(EventPricingException.class);
        assertThat(zone("0." + "0".repeat(16382) + "1").amount()).isGreaterThan(BigDecimal.ZERO);
    }
}
