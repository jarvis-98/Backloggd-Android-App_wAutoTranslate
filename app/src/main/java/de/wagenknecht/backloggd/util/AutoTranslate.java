package de.wagenknecht.backloggd.util;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.preference.PreferenceManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * In-page translation preferences and batched translation client backed by Google Translate's
 * lightweight JSON endpoint, keeping the WebView directly on backloggd.com.
 */
public final class AutoTranslate {

    public static final String PREF_KEY = "auto_translate_enabled";
    public static final String PREF_TARGET_LANG = "auto_translate_target_lang";
    public static final String DEFAULT_TARGET_LANG = "en";

    private static final String TAG = "AutoTranslate";
    private static final String TRANSLATE_ENDPOINT =
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&dt=t&tl=";
    private static final int TIMEOUT_MS = 10000;
    private static final int MAX_BATCH_TEXTS = 25;
    private static final int MAX_SINGLE_TEXT_CHARS = 2500;
    private static final int MAX_CHUNK_CHARS = 1800;
    private static final int CACHE_MAX_ENTRIES = 1000;

    private static final ExecutorService TRANSLATE_EXECUTOR = Executors.newFixedThreadPool(2);
    private static final Map<String, String> TRANSLATION_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > CACHE_MAX_ENTRIES;
                }
            });

    public interface BatchCallback {
        void onTranslated(@NonNull String translationsJson);
    }

    @VisibleForTesting
    static final class TranslationResponse {
        @NonNull
        final String translatedText;
        @Nullable
        final String detectedSourceLang;

        TranslationResponse(@NonNull String translatedText, @Nullable String detectedSourceLang) {
            this.translatedText = translatedText;
            this.detectedSourceLang = detectedSourceLang;
        }
    }

    private AutoTranslate() {}

    public static boolean isEnabled(@NonNull Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_KEY, false);
    }

    public static boolean hasUserChoice(@NonNull Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context).contains(PREF_KEY);
    }

    public static void setEnabled(@NonNull Context context, boolean enabled) {
        PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean(PREF_KEY, enabled)
                .apply();
    }

    @NonNull
    public static String getTargetLanguage(@NonNull Context context) {
        String lang = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(PREF_TARGET_LANG, DEFAULT_TARGET_LANG);
        return normalizeTargetLanguage(lang);
    }

    @NonNull
    @VisibleForTesting
    static String normalizeTargetLanguage(@Nullable String lang) {
        if (lang == null) {
            return DEFAULT_TARGET_LANG;
        }
        String trimmed = lang.trim();
        if (trimmed.isEmpty() || trimmed.length() > 12) {
            return DEFAULT_TARGET_LANG;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '-') {
                return DEFAULT_TARGET_LANG;
            }
        }
        return trimmed;
    }

    /**
     * Translates a JSON array of unique page strings asynchronously and delivers a JSON array of
     * translated strings (or original/null entries on failure) aligned by index.
     */
    public static void translateBatchAsync(@NonNull String textsJson, @NonNull String targetLang,
                                           @NonNull BatchCallback callback) {
        List<String> texts = parseTextBatch(textsJson);
        if (texts.isEmpty()) {
            callback.onTranslated("[]");
            return;
        }
        String normalizedLang = normalizeTargetLanguage(targetLang);

        List<String> resolved = new ArrayList<>(texts.size());
        List<Integer> uncachedIndices = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            String original = texts.get(i);
            String cached = TRANSLATION_CACHE.get(cacheKey(normalizedLang, original));
            resolved.add(cached);
            if (cached == null && !original.isEmpty() && original.length() <= MAX_SINGLE_TEXT_CHARS) {
                uncachedIndices.add(i);
            }
        }

        if (uncachedIndices.isEmpty()) {
            callback.onTranslated(toJsonArray(resolved));
            return;
        }

        TRANSLATE_EXECUTOR.execute(() -> {
            translateUncached(texts, uncachedIndices, resolved, normalizedLang);
            callback.onTranslated(toJsonArray(resolved));
        });
    }

    private static void translateUncached(@NonNull List<String> texts,
                                          @NonNull List<Integer> uncachedIndices,
                                          @NonNull List<String> resolved,
                                          @NonNull String targetLang) {
        List<Integer> singleLineChunk = new ArrayList<>();
        int chunkChars = 0;

        for (int idx : uncachedIndices) {
            String text = texts.get(idx);
            if (text.indexOf('\n') >= 0) {
                flushSingleLineChunk(texts, singleLineChunk, resolved, targetLang);
                singleLineChunk.clear();
                chunkChars = 0;
                translateSingleItem(text, idx, resolved, targetLang);
                continue;
            }

            if (!singleLineChunk.isEmpty() && chunkChars + text.length() + 1 > MAX_CHUNK_CHARS) {
                flushSingleLineChunk(texts, singleLineChunk, resolved, targetLang);
                singleLineChunk.clear();
                chunkChars = 0;
            }
            singleLineChunk.add(idx);
            chunkChars += text.length() + 1;
        }

        if (!singleLineChunk.isEmpty()) {
            flushSingleLineChunk(texts, singleLineChunk, resolved, targetLang);
        }
    }

    private static void flushSingleLineChunk(@NonNull List<String> texts,
                                             @NonNull List<Integer> indices,
                                             @NonNull List<String> resolved,
                                             @NonNull String targetLang) {
        if (indices.size() == 1) {
            int idx = indices.get(0);
            translateSingleItem(texts.get(idx), idx, resolved, targetLang);
            return;
        }

        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < indices.size(); i++) {
            if (i > 0) {
                joined.append('\n');
            }
            joined.append(texts.get(indices.get(i)));
        }

        TranslationResponse response = requestTranslation(joined.toString(), targetLang);
        if (response != null) {
            String[] lines = response.translatedText.split("\n", -1);
            if (lines.length == indices.size()) {
                for (int i = 0; i < indices.size(); i++) {
                    int idx = indices.get(i);
                    String original = texts.get(idx);
                    String translated = lines[i].trim().isEmpty() ? original : lines[i];
                    resolved.set(idx, translated);
                    TRANSLATION_CACHE.put(cacheKey(targetLang, original), translated);
                }
                return;
            }
        }

        // Fallback if Google merged or split lines inside the batch.
        for (int idx : indices) {
            translateSingleItem(texts.get(idx), idx, resolved, targetLang);
        }
    }

    private static void translateSingleItem(@NonNull String original, int index,
                                            @NonNull List<String> resolved,
                                            @NonNull String targetLang) {
        TranslationResponse response = requestTranslation(original, targetLang);
        if (response == null) {
            return;
        }
        String translated = isSameLanguage(response.detectedSourceLang, targetLang)
                ? original
                : response.translatedText;
        resolved.set(index, translated);
        TRANSLATION_CACHE.put(cacheKey(targetLang, original), translated);
    }

    @VisibleForTesting
    static boolean isSameLanguage(@Nullable String detected, @NonNull String targetLang) {
        if (detected == null || detected.isEmpty()) {
            return false;
        }
        String d = detected.toLowerCase();
        String t = targetLang.toLowerCase();
        if (d.equals(t)) {
            return true;
        }
        int dDash = d.indexOf('-');
        int tDash = t.indexOf('-');
        String dBase = dDash > 0 ? d.substring(0, dDash) : d;
        String tBase = tDash > 0 ? t.substring(0, tDash) : t;
        return dBase.equals(tBase);
    }

    @Nullable
    private static TranslationResponse requestTranslation(@NonNull String text, @NonNull String targetLang) {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(TRANSLATE_ENDPOINT + urlEncode(targetLang));
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            connection.setRequestProperty("User-Agent", "Backloggd-Android-App");

            byte[] payload = ("q=" + urlEncode(text)).getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(payload);
            }

            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "Translation request failed with status " + connection.getResponseCode());
                return null;
            }
            try (InputStream in = connection.getInputStream()) {
                return parseTranslateResponse(readAll(in));
            }
        } catch (IOException e) {
            Log.w(TAG, "Translation request failed.", e);
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    @VisibleForTesting
    @Nullable
    static TranslationResponse parseTranslateResponse(@Nullable String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            JSONArray root = new JSONArray(json);
            JSONArray sentences = root.optJSONArray(0);
            if (sentences == null) {
                return null;
            }
            StringBuilder translated = new StringBuilder();
            for (int i = 0; i < sentences.length(); i++) {
                JSONArray segment = sentences.optJSONArray(i);
                if (segment == null || segment.isNull(0)) {
                    continue;
                }
                String piece = segment.optString(0, "");
                translated.append(piece);
            }
            String detectedLang = root.isNull(2) ? null : root.optString(2, null);
            return new TranslationResponse(translated.toString(), detectedLang);
        } catch (JSONException e) {
            return null;
        }
    }

    @VisibleForTesting
    @NonNull
    static List<String> parseTextBatch(@Nullable String textsJson) {
        if (textsJson == null || textsJson.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            JSONArray arr = new JSONArray(textsJson);
            int count = Math.min(arr.length(), MAX_BATCH_TEXTS);
            List<String> texts = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String value = arr.isNull(i) ? "" : arr.optString(i, "");
                texts.add(value);
            }
            return texts;
        } catch (JSONException e) {
            return Collections.emptyList();
        }
    }

    @NonNull
    private static String toJsonArray(@NonNull List<String> items) {
        JSONArray arr = new JSONArray();
        for (String item : items) {
            arr.put(item != null ? item : JSONObject.NULL);
        }
        return arr.toString();
    }

    @NonNull
    private static String cacheKey(@NonNull String targetLang, @NonNull String text) {
        return targetLang + '\0' + text;
    }

    @VisibleForTesting
    static void clearCache() {
        TRANSLATION_CACHE.clear();
    }

    @NonNull
    private static String readAll(@NonNull InputStream in) throws IOException {
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buffer = new char[4096];
            int n;
            while ((n = reader.read(buffer)) > 0) {
                text.append(buffer, 0, n);
            }
        }
        return text.toString();
    }

    @NonNull
    private static String urlEncode(@NonNull String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 is always supported.", e);
        }
    }
}
