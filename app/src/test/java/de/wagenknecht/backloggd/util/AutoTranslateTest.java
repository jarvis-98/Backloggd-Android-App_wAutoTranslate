package de.wagenknecht.backloggd.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class AutoTranslateTest {

    @Test
    public void normalizeTargetLanguage_acceptsValidTagsAndFallsBackToEnglish() {
        assertEquals("en", AutoTranslate.normalizeTargetLanguage("en"));
        assertEquals("zh-CN", AutoTranslate.normalizeTargetLanguage(" zh-CN "));
        assertEquals("ja", AutoTranslate.normalizeTargetLanguage("ja"));

        assertEquals("en", AutoTranslate.normalizeTargetLanguage(null));
        assertEquals("en", AutoTranslate.normalizeTargetLanguage(""));
        assertEquals("en", AutoTranslate.normalizeTargetLanguage("   "));
        assertEquals("en", AutoTranslate.normalizeTargetLanguage("en&evil=1"));
        assertEquals("en", AutoTranslate.normalizeTargetLanguage("too-long-language-tag"));
    }

    @Test
    public void isSameLanguage_matchesExactAndBaseLanguageCodes() {
        assertTrue(AutoTranslate.isSameLanguage("en", "en"));
        assertTrue(AutoTranslate.isSameLanguage("EN", "en"));
        assertTrue(AutoTranslate.isSameLanguage("zh-CN", "zh-TW"));
        assertTrue(AutoTranslate.isSameLanguage("pt-BR", "pt"));

        assertFalse(AutoTranslate.isSameLanguage(null, "en"));
        assertFalse(AutoTranslate.isSameLanguage("", "en"));
        assertFalse(AutoTranslate.isSameLanguage("ja", "en"));
    }

    @Test
    public void parseTranslateResponse_extractsJoinedSegmentsAndDetectedLanguage() {
        String payload = "[[[\"Great game. \",\"Excelente juego. \",null,null,10],"
                + "[\"Highly recommended.\",\"Muy recomendable.\",null,null,10]],"
                + "null,\"es\"]";
        AutoTranslate.TranslationResponse parsed = AutoTranslate.parseTranslateResponse(payload);
        assertNotNull(parsed);
        assertEquals("Great game. Highly recommended.", parsed.translatedText);
        assertEquals("es", parsed.detectedSourceLang);
    }

    @Test
    public void parseTranslateResponse_handlesNullOrInvalidJson() {
        assertNull(AutoTranslate.parseTranslateResponse(null));
        assertNull(AutoTranslate.parseTranslateResponse(""));
        assertNull(AutoTranslate.parseTranslateResponse("{not-an-array"));
        assertNull(AutoTranslate.parseTranslateResponse("[null]"));
    }

    @Test
    public void parseTextBatch_parsesValidArrayAndCapsBatchSize() {
        List<String> parsed = AutoTranslate.parseTextBatch("[\"Hola\",\"Mundo\",null]");
        assertEquals(3, parsed.size());
        assertEquals("Hola", parsed.get(0));
        assertEquals("Mundo", parsed.get(1));
        assertEquals("", parsed.get(2));

        assertTrue(AutoTranslate.parseTextBatch("").isEmpty());
        assertTrue(AutoTranslate.parseTextBatch("not-json").isEmpty());
    }
}
