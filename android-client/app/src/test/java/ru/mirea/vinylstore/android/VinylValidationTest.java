package ru.mirea.vinylstore.android;

import static org.junit.Assert.*;

import java.math.BigDecimal;
import org.junit.Test;

public class VinylValidationTest {
    @Test public void passwordRequiresMixedCharactersAndExcludesEmailLocalPart() {
        VinylValidation.password("Example!2026-X", "viewer@example.invalid");
        assertThrows(IllegalArgumentException.class,
                () -> VinylValidation.password("example2026xx", "viewer@example.invalid"));
        assertThrows(IllegalArgumentException.class,
                () -> VinylValidation.password("Sample!2026-X", "sample@example.invalid"));
    }

    @Test public void orderAmountAcceptsKopecksAndRejectsInvalidAmounts() {
        assertEquals(new BigDecimal("1250.50"), VinylValidation.money("1250,50", "9999999999.99"));
        assertThrows(IllegalArgumentException.class,
                () -> VinylValidation.money("1250.501", "9999999999.99"));
        assertThrows(IllegalArgumentException.class,
                () -> VinylValidation.money("0", "9999999999.99"));
    }

    @Test public void orderStatusAndPriorityAreTranslatedForUi() {
        assertEquals("Отправлен", VinylValidation.label("SHIPPED"));
        assertEquals("Не применяется", VinylValidation.label("NOT_APPLICABLE"));
        assertEquals("FUTURE_STATUS", VinylValidation.label("FUTURE_STATUS"));
    }
}
