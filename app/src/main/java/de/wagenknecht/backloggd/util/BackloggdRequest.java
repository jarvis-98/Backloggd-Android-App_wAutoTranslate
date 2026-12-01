package de.wagenknecht.backloggd.util;

import static de.wagenknecht.backloggd.ApiConstants.BACKLOGGD_URL;

import android.content.Context;
import android.webkit.WebSettings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.jsoup.Connection;
import org.jsoup.Jsoup;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;

public final class BackloggdRequest {

    private static final int TIMEOUT_MS = 15000;
    @Nullable
    private static volatile String cachedUserAgent;

    private BackloggdRequest() {}

    public static Connection forUrl(@NonNull Context context, @NonNull String url, @Nullable String cookies) {
        Connection conn = Jsoup.connect(url)
                .userAgent(userAgent(context))
                .timeout(TIMEOUT_MS)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", BACKLOGGD_URL + "/")
                .header("Upgrade-Insecure-Requests", "1")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", "same-origin")
                .header("Sec-Fetch-User", "?1")
                .ignoreHttpErrors(true);
        if (cookies != null && !cookies.isEmpty()) {
            conn.header("Cookie", cookies);
        }
        return conn;
    }

    @NonNull
    private static String userAgent(@NonNull Context context) {
        String ua = cachedUserAgent;
        if (ua != null) {
            return ua;
        }
        ua = WebSettings.getDefaultUserAgent(context.getApplicationContext());
        cachedUserAgent = ua;
        return ua;
    }

    /**
     * True for HTTP statuses that may succeed on retry (timeout, rate limit, or server error).
     * Auth/client errors such as 401, 403, or 404 are permanent and must not retry in a loop.
     */
    public static boolean isRetryableStatus(int statusCode) {
        return statusCode == 408 || statusCode == 429 || (statusCode >= 500 && statusCode <= 599);
    }

    /** True when Jsoup followed a redirect onto Backloggd's login page. */
    public static boolean isLoginRedirect(@NonNull Connection.Response response) {
        URL finalUrl = response.url();
        return finalUrl != null && isLoginUrl(finalUrl.toString());
    }

    public static boolean isLoginUrl(@Nullable String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        try {
            String path = new URI(url).getPath();
            return path != null && (path.equals("/login") || path.startsWith("/login/"));
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
