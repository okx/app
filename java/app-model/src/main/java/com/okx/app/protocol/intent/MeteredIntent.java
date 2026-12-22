package com.okx.app.protocol.intent;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okx.app.protocol.Protocol;

public record MeteredIntent(String ceiling, Meter meter, String memo) implements PaymentIntent {
    public static final String KIND = "metered";

    public MeteredIntent {
        Protocol.amount(ceiling, "intent.ceiling");
        Protocol.required(meter, "intent.meter");
    }

    @Override
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String kind() {
        return KIND;
    }

    public record Meter(String unit, String unitPrice, Integer precision, String description) {
        public Meter {
            Protocol.required(unit, "meter.unit");
            Protocol.amount(unitPrice, "meter.unitPrice");
            if (precision != null && precision < 1) {
                throw new IllegalArgumentException("meter.precision must be positive");
            }
        }
    }
}
