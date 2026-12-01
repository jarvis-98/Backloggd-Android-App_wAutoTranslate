package de.wagenknecht.backloggd.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AutoTranslateTest {

    @Test
    public void proxyUrl_wrapsBackloggdUrlsAndPreventsDoubleWrapping() {
        assertEquals(
                "https://translate.google.com/translate?sl=auto&tl=en&u=https%3A%2F%2Fbackloggd.com%2Fgames%2Fhollow-knight%2F",
                AutoTranslate.proxyUrl("https://backloggd.com/games/hollow-knight/"));

        assertEquals(
                "https://translate.google.com/translate?sl=auto&tl=en&u=https%3A%2F%2Fbackloggd.com%2Fgames%2Fhollow-knight%2F",
                AutoTranslate.proxyUrl(
                        "https://backloggd-com.translate.goog/games/hollow-knight/?_x_tr_sl=auto&_x_tr_tl=en&_x_tr_hl=en"));
    }

    @Test
    public void proxyUrl_fallsBackToHomeForNullOrNonBackloggdUrls() {
        assertEquals(
                "https://translate.google.com/translate?sl=auto&tl=en&u=https%3A%2F%2Fbackloggd.com%2F",
                AutoTranslate.proxyUrl(null));
        assertEquals(
                "https://translate.google.com/translate?sl=auto&tl=en&u=https%3A%2F%2Fbackloggd.com%2F",
                AutoTranslate.proxyUrl("https://evil.com/"));
    }

    @Test
    public void unwrapBackloggdUrl_restoresCanonicalBackloggdUrls() {
        assertEquals(
                "https://backloggd.com/games/elden-ring/",
                AutoTranslate.unwrapBackloggdUrl("https://backloggd.com/games/elden-ring/"));
        assertEquals(
                "https://backloggd.com/search?q=zelda",
                AutoTranslate.unwrapBackloggdUrl(
                        "https://backloggd-com.translate.goog/search?_x_tr_sl=auto&q=zelda&_x_tr_tl=en"));
        assertEquals(
                "https://www.backloggd.com/u/Tysk/",
                AutoTranslate.unwrapBackloggdUrl(
                        "https://www-backloggd-com.translate.goog/u/Tysk/?_x_tr_sl=auto&_x_tr_tl=en"));
        assertEquals(
                "https://backloggd.com/u/Tysk/",
                AutoTranslate.unwrapBackloggdUrl(
                        "https://translate.google.com/translate?sl=auto&tl=en&u=https%3A%2F%2Fbackloggd.com%2Fu%2FTysk%2F"));
    }

    @Test
    public void unwrapBackloggdUrl_rejectsUnsafeOrExternalUrls() {
        assertNull(AutoTranslate.unwrapBackloggdUrl(null));
        assertNull(AutoTranslate.unwrapBackloggdUrl("http://backloggd-com.translate.goog/"));
        assertNull(AutoTranslate.unwrapBackloggdUrl("https://evil-com.translate.goog/"));
        assertNull(AutoTranslate.unwrapBackloggdUrl("https://example.com\\@backloggd-com.translate.goog/"));
        assertNull(AutoTranslate.unwrapBackloggdUrl("https://user@backloggd-com.translate.goog/"));
        assertNull(AutoTranslate.unwrapBackloggdUrl(
                "https://translate.google.com/translate?sl=auto&tl=en&u=https%3A%2F%2Fevil.com%2F"));
    }

    @Test
    public void isAllowedProxyUrl_allowsOnlyBackloggdTranslateProxyUrls() {
        assertTrue(AutoTranslate.isAllowedProxyUrl(
                "https://translate.google.com/translate?sl=auto&tl=en&u=https%3A%2F%2Fbackloggd.com%2F"));
        assertTrue(AutoTranslate.isAllowedProxyUrl(
                "https://backloggd-com.translate.goog/games/hades/?_x_tr_sl=auto&_x_tr_tl=en"));
        assertTrue(AutoTranslate.isAllowedProxyUrl(
                "https://www-backloggd-com.translate.goog/"));

        assertFalse(AutoTranslate.isAllowedProxyUrl(
                "https://translate.google.com/translate?sl=auto&tl=en&u=https%3A%2F%2Fexample.com%2F"));
        assertFalse(AutoTranslate.isAllowedProxyUrl("https://translate.google.com/about"));
        assertFalse(AutoTranslate.isAllowedProxyUrl("https://example-com.translate.goog/"));
        assertFalse(AutoTranslate.isAllowedProxyUrl("http://backloggd-com.translate.goog/"));
        assertFalse(AutoTranslate.isAllowedProxyUrl("javascript:alert(1)"));
    }

    @Test
    public void isTranslatedBackloggdPage_matchesOnlyTranslatedBackloggdHosts() {
        assertTrue(AutoTranslate.isTranslatedBackloggdPage("https://backloggd-com.translate.goog/"));
        assertTrue(AutoTranslate.isTranslatedBackloggdPage("https://www-backloggd-com.translate.goog/u/Tysk/"));
        assertFalse(AutoTranslate.isTranslatedBackloggdPage("https://translate.google.com/translate?u=https://backloggd.com/"));
        assertFalse(AutoTranslate.isTranslatedBackloggdPage("https://backloggd.com/"));
    }
}
