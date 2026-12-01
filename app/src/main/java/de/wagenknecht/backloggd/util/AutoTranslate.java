package de.wagenknecht.backloggd.util;

import static de.wagenknecht.backloggd.ApiConstants.BACKLOGGD_URL;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Opt-in Google Translate web proxy helpers for Backloggd pages.
 */
public final class AutoTranslate {

    public static final String PREF_KEY = "auto_translate_enabled";

    private static final String TRANSLATE_PROXY_BASE = "https://translate.google.com/translate?sl=auto&tl=en&u=";
    private static final String TRANSLATE_HOST = "translate.google.com";
    private static final String TRANSLATE_USERCONTENT_HOST = "translate.googleusercontent.com";
    private static final String TRANSLATED_BACKLOGGD_HOST = "backloggd-com.translate.goog";
    private static final String TRANSLATED_WWW_BACKLOGGD_HOST = "www-backloggd-com.translate.goog";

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

    /**
     * Wraps a Backloggd URL in the Google Translate web proxy. Non-Backloggd or invalid URLs fall
     * back to the Backloggd home URL.
     */
    @NonNull
    public static String proxyUrl(@Nullable String targetUrl) {
        String cleanTarget = unwrapBackloggdUrl(targetUrl);
        if (cleanTarget == null) {
            cleanTarget = BACKLOGGD_URL + "/";
        }
        return TRANSLATE_PROXY_BASE + urlEncode(cleanTarget);
    }

    /**
     * True for Google Translate proxy hosts serving translated Backloggd pages.
     */
    public static boolean isAllowedProxyUrl(@Nullable String url) {
        URI uri = parseSafeHttpsUri(url);
        if (uri == null) {
            return false;
        }
        String host = uri.getHost();
        if (isTranslatedBackloggdHost(host)) {
            return true;
        }
        if (TRANSLATE_HOST.equalsIgnoreCase(host)) {
            String path = uri.getPath();
            if (!"/translate".equals(path)) {
                return false;
            }
            String wrapped = extractQueryParam(uri.getRawQuery(), "u");
            return wrapped != null && unwrapBackloggdUrl(wrapped) != null;
        }
        if (TRANSLATE_USERCONTENT_HOST.equalsIgnoreCase(host)) {
            String wrapped = extractQueryParam(uri.getRawQuery(), "u");
            return wrapped == null || unwrapBackloggdUrl(wrapped) != null;
        }
        return false;
    }

    /**
     * True specifically for a translated Backloggd document host (as opposed to the outer
     * translate.google.com wrapper).
     */
    public static boolean isTranslatedBackloggdPage(@Nullable String url) {
        URI uri = parseSafeHttpsUri(url);
        return uri != null && isTranslatedBackloggdHost(uri.getHost());
    }

    /**
     * Extracts a safe HTTPS Backloggd URL from either a direct Backloggd URL or a Google Translate
     * proxy URL, stripping Google Translate's internal {@code _x_tr_*} query parameters.
     */
    @Nullable
    public static String unwrapBackloggdUrl(@Nullable String url) {
        URI uri = parseSafeHttpsUri(url);
        if (uri == null) {
            return null;
        }
        String host = uri.getHost();
        if (isBackloggdHost(host)) {
            return url;
        }
        if (isTranslatedBackloggdHost(host)) {
            String canonicalHost = TRANSLATED_WWW_BACKLOGGD_HOST.equalsIgnoreCase(host)
                    ? "www.backloggd.com"
                    : "backloggd.com";
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) {
                path = "/";
            }
            String query = stripTranslateQueryParams(uri.getRawQuery());
            String fragment = uri.getRawFragment();
            StringBuilder rebuilt = new StringBuilder("https://")
                    .append(canonicalHost)
                    .append(path);
            if (query != null && !query.isEmpty()) {
                rebuilt.append('?').append(query);
            }
            if (fragment != null && !fragment.isEmpty()) {
                rebuilt.append('#').append(fragment);
            }
            return rebuilt.toString();
        }
        if (TRANSLATE_HOST.equalsIgnoreCase(host) || TRANSLATE_USERCONTENT_HOST.equalsIgnoreCase(host)) {
            String wrapped = extractQueryParam(uri.getRawQuery(), "u");
            if (wrapped == null) {
                return null;
            }
            URI inner = parseSafeHttpsUri(wrapped);
            if (inner != null && isBackloggdHost(inner.getHost())) {
                return wrapped;
            }
            return null;
        }
        return null;
    }

    private static boolean isBackloggdHost(@Nullable String host) {
        return "backloggd.com".equalsIgnoreCase(host) || "www.backloggd.com".equalsIgnoreCase(host);
    }

    private static boolean isTranslatedBackloggdHost(@Nullable String host) {
        return TRANSLATED_BACKLOGGD_HOST.equalsIgnoreCase(host)
                || TRANSLATED_WWW_BACKLOGGD_HOST.equalsIgnoreCase(host);
    }

    @Nullable
    private static URI parseSafeHttpsUri(@Nullable String url) {
        if (url == null || url.indexOf('\\') >= 0) {
            return null;
        }
        try {
            URI uri = new URI(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getRawUserInfo() != null
                    || uri.getHost() == null) {
                return null;
            }
            return uri;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    @Nullable
    private static String extractQueryParam(@Nullable String rawQuery, @NonNull String key) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return null;
        }
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            String rawName = eq >= 0 ? pair.substring(0, eq) : pair;
            if (key.equals(urlDecode(rawName))) {
                String rawVal = eq >= 0 ? pair.substring(eq + 1) : "";
                return urlDecode(rawVal);
            }
        }
        return null;
    }

    @Nullable
    private static String stripTranslateQueryParams(@Nullable String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return null;
        }
        StringBuilder kept = new StringBuilder();
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String rawName = eq >= 0 ? pair.substring(0, eq) : pair;
            String name = urlDecode(rawName);
            if (name.startsWith("_x_tr_")) {
                continue;
            }
            if (kept.length() > 0) {
                kept.append('&');
            }
            kept.append(pair);
        }
        return kept.toString();
    }

    @NonNull
    private static String urlEncode(@NonNull String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 is always supported.", e);
        }
    }

    @NonNull
    private static String urlDecode(@NonNull String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 is always supported.", e);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
