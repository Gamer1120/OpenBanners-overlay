package org.openbanners.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class FieldTripLinkTest {
    private static final String PAGE = "https://www.fieldtripper.com/c/hwxnqSXFsxY=/";

    @Test
    public void recognisesFieldTripPages() {
        assertTrue(FieldTripLink.isFieldTripPage(PAGE));
        assertTrue(FieldTripLink.isFieldTripPage("https://fieldtripper.com/c/hwxnqSXFsxY=/"));
        assertTrue(FieldTripLink.isFieldTripPage("http://www.fieldtripper.com/c/abc"));
        assertTrue(FieldTripLink.isFieldTripPage("https://WWW.FieldTripper.com/c/abc?x=1#y"));
        assertTrue(FieldTripLink.isFieldTripPage("https://www.fieldtripper.com:443/c/abc"));
    }

    @Test
    public void rejectsOtherLinks() {
        assertFalse(FieldTripLink.isFieldTripPage(null));
        assertFalse(FieldTripLink.isFieldTripPage(""));
        assertFalse(FieldTripLink.isFieldTripPage("https://www.fieldtripper.com/"));
        assertFalse(FieldTripLink.isFieldTripPage("https://www.fieldtripper.com/c/"));
        assertFalse(FieldTripLink.isFieldTripPage("https://www.fieldtripper.com/about"));
        assertFalse(FieldTripLink.isFieldTripPage("https://www.fieldtripper.com.evil.example/c/abc"));
        assertFalse(FieldTripLink.isFieldTripPage("https://evilfieldtripper.com/c/abc"));
        assertFalse(FieldTripLink.isFieldTripPage("https://user@www.fieldtripper.com/c/abc"));
        assertFalse(FieldTripLink.isFieldTripPage("https://www.fieldtripper.com:8443/c/abc"));
        assertFalse(FieldTripLink.isFieldTripPage("ftp://www.fieldtripper.com/c/abc"));
        assertFalse(FieldTripLink.isFieldTripPage("javascript:alert(1)"));
        assertFalse(FieldTripLink.isFieldTripPage("https://bannergress.com/banner/abc"));
    }

    @Test
    public void skipsOnlyFromAnAppWhileABannerRuns() {
        assertEquals(FieldTripLink.Action.SKIP, FieldTripLink.decide(PAGE, false, true));
        assertEquals(FieldTripLink.Action.OPEN_IN_BROWSER, FieldTripLink.decide(PAGE, false, false));
        assertEquals(FieldTripLink.Action.OPEN_IN_SOURCE_BROWSER, FieldTripLink.decide(PAGE, true, true));
        assertEquals(FieldTripLink.Action.OPEN_IN_SOURCE_BROWSER, FieldTripLink.decide(PAGE, true, false));
        assertEquals(FieldTripLink.Action.OPEN_IN_BROWSER,
                FieldTripLink.decide("https://www.fieldtripper.com/", false, true));
    }
}
