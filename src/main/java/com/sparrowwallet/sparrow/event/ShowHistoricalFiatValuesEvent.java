package com.sparrowwallet.sparrow.event;

public class ShowHistoricalFiatValuesEvent {
    private final boolean showFiatValues;

    public ShowHistoricalFiatValuesEvent(boolean showFiatValues) {
        this.showFiatValues = showFiatValues;
    }

    public boolean isShowFiatValues() {
        return showFiatValues;
    }
}
