package com.ogadassi.parkingmessenger.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TextTest {
    @Test fun localIsraeliNumber() = assertEquals("972541234567", Phone.normalize("054-123 4567"))
    @Test fun plusNumber() = assertEquals("972541234567", Phone.normalize("+972 54-123-4567"))
    @Test fun doubleZeroNumber() = assertEquals("972541234567", Phone.normalize("00972541234567"))
    @Test fun alreadyInternational() = assertEquals("972541234567", Phone.normalize("972541234567"))
    @Test fun foreignWithPlus() = assertEquals("14155550123", Phone.normalize("+1 (415) 555-0123"))
    @Test fun empty() = assertEquals("", Phone.normalize("  "))
    @Test fun prettyIsraeli() = assertEquals("054-123-4567", Phone.pretty("972541234567"))

    @Test fun templateFills() = assertEquals(
        "🚗 חניתי את האוטו בהרצל 12, רמת גן\n🕒 18:42",
        MessageTemplate.render(Store.DEFAULT_TEMPLATE, "האוטו", "הרצל 12, רמת גן", "18:42", "4.12"),
    )

    @Test fun templateWithoutAddress() = assertEquals(
        "🚗 חניתי את האוטו במיקום המצורף\n🕒 18:42",
        MessageTemplate.render(Store.DEFAULT_TEMPLATE, "האוטו", null, "18:42", "4.12"),
    )
}
