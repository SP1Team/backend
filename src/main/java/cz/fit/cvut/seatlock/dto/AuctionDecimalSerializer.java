package cz.fit.cvut.seatlock.dto;

import java.math.BigDecimal;
import tools.jackson.databind.ser.std.ToStringSerializerBase;

/** Preserve every decimal digit without exponent notation or JavaScript number coercion. */
public final class AuctionDecimalSerializer extends ToStringSerializerBase {
    public AuctionDecimalSerializer() { super(BigDecimal.class); }

    @Override
    public String valueToString(Object value) { return ((BigDecimal) value).toPlainString(); }
}
