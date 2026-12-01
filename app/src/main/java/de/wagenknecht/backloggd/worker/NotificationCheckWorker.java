package de.wagenknecht.backloggd.worker;

import static de.wagenknecht.backloggd.ApiConstants.NOTIFICATION_URL;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;
import android.webkit.CookieManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.preference.PreferenceManager;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.jsoup.Connection;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import de.wagenknecht.backloggd.R;
import de.wagenknecht.backloggd.util.BackloggdRequest;
import de.wagenknecht.backloggd.util.ImageDownloader;
import de.wagenknecht.backloggd.util.PushNotifications;

public class NotificationCheckWorker extends Worker {

    private static final String TAG = "NotificationCheckWorker";
    public static final String WORK_NAME = "NotificationCheck";
    private static final String PREF_INTERVAL = "notification_interval";
    private static final long DEFAULT_INTERVAL_MINUTES = 15;
    private static final long MIN_INTERVAL_MINUTES = 15;
    /** Interval value the settings screen uses for "Never". */
    static final long INTERVAL_NEVER = -1;
    static final int MAX_RETRY_ATTEMPTS = 3;
    private static final ExecutorService SCHEDULER_EXECUTOR = Executors.newSingleThreadExecutor();

    public NotificationCheckWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    /**
     * Ensures the periodic check is scheduled using the stored interval without resetting an
     * already-scheduled timer. Safe to call on every app launch.
     */
    public static void ensureScheduled(@NonNull Context context) {
        Context appContext = context.getApplicationContext();
        SCHEDULER_EXECUTOR.execute(() -> {
            long intervalMinutes = readStoredIntervalMinutes(appContext);
            scheduleWithPolicy(appContext, intervalMinutes, ExistingPeriodicWorkPolicy.KEEP);
        });
    }

    /**
     * Schedules or updates the periodic check, or cancels it when the user picked "Never". Takes
     * the interval explicitly because the settings screen has to act on the new value before it
     * is persisted.
     */
    public static void schedule(@NonNull Context context, long intervalMinutes) {
        scheduleWithPolicy(context.getApplicationContext(), intervalMinutes, ExistingPeriodicWorkPolicy.UPDATE);
    }

    private static void scheduleWithPolicy(@NonNull Context context, long intervalMinutes,
                                           @NonNull ExistingPeriodicWorkPolicy policy) {
        if (intervalMinutes == INTERVAL_NEVER) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME);
            Log.d(TAG, "Notification worker cancelled by user setting.");
            return;
        }

        long effectiveInterval = Math.max(intervalMinutes, MIN_INTERVAL_MINUTES);
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();

        PeriodicWorkRequest request =
                new PeriodicWorkRequest.Builder(NotificationCheckWorker.class, effectiveInterval, TimeUnit.MINUTES)
                        .setConstraints(constraints)
                        .build();

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, policy, request);

        Log.d(TAG, "Notification worker scheduled (" + policy + ") for every " + effectiveInterval + " minutes.");
    }

    private static long readStoredIntervalMinutes(@NonNull Context context) {
        String stored = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(PREF_INTERVAL, String.valueOf(DEFAULT_INTERVAL_MINUTES));
        return parseIntervalMinutes(stored);
    }

    @VisibleForTesting
    public static long parseIntervalMinutes(@Nullable String raw) {
        if (raw == null) {
            return DEFAULT_INTERVAL_MINUTES;
        }
        try {
            long value = Long.parseLong(raw.trim());
            if (value == INTERVAL_NEVER) {
                return INTERVAL_NEVER;
            }
            return Math.max(value, MIN_INTERVAL_MINUTES);
        } catch (NumberFormatException e) {
            return DEFAULT_INTERVAL_MINUTES;
        }
    }

    @VisibleForTesting
    static boolean shouldRetryStatus(int statusCode, int runAttemptCount) {
        return BackloggdRequest.isRetryableStatus(statusCode) && shouldRetryAttempt(runAttemptCount);
    }

    @VisibleForTesting
    static boolean shouldRetryAttempt(int runAttemptCount) {
        return runAttemptCount < MAX_RETRY_ATTEMPTS;
    }

    @NonNull
    @Override
    public Result doWork() {
        Log.d(TAG, "Worker started. Checking for notifications.");

        // Fetching the page marks every notification as read on Backloggd. Without a way to show
        // them, a check would only make them disappear unseen.
        if (!PushNotifications.canPost(getApplicationContext(), PushNotifications.Channel.BACKLOGGD)) {
            Log.d(TAG, "Notifications are switched off. Skipping the check.");
            return Result.success();
        }

        String cookies = CookieManager.getInstance().getCookie(NOTIFICATION_URL);
        if (cookies == null || cookies.isEmpty()) {
            Log.w(TAG, "Could not get cookies. User is probably not logged in. Aborting.");
            return Result.success();
        }

        try {
            Connection.Response response = BackloggdRequest
                    .forUrl(getApplicationContext(), NOTIFICATION_URL, cookies)
                    .execute();
            int statusCode = response.statusCode();
            if (statusCode == 401 || statusCode == 403 || BackloggdRequest.isLoginRedirect(response)) {
                Log.w(TAG, "Session expired or unauthorized while checking notifications (status "
                        + statusCode + ").");
                return Result.failure();
            }
            if (statusCode != 200) {
                Log.w(TAG, "Notifications request returned status " + statusCode + ". Body excerpt: "
                        + response.body().substring(0, Math.min(500, response.body().length())));
                return shouldRetryStatus(statusCode, getRunAttemptCount())
                        ? Result.retry()
                        : Result.failure();
            }
            Document doc = response.parse();

            if (doc.select(".notification").isEmpty()) {
                // Not even read notifications: likely not the page we expect, e.g. after a redesign.
                Log.w(TAG, "Notifications page has no .notification elements; its markup may have changed. Title: "
                        + doc.title());
            }
            List<UnreadNotification> unreadNotifications = parseUnread(doc);

            if (!unreadNotifications.isEmpty()) {
                Log.i(TAG, unreadNotifications.size() + " unread notifications found!");
                for (UnreadNotification notification : unreadNotifications) {
                    // They are already marked as read on the site; one failing must not cost the rest.
                    try {
                        String title = getApplicationContext().getString(notification.titleRes);

                        Bitmap image = null;
                        if (!notification.imageUrl.isEmpty()) {
                            image = ImageDownloader.downloadDownsampled(notification.imageUrl);
                        }

                        PushNotifications.post(getApplicationContext(), PushNotifications.Channel.BACKLOGGD,
                                notification.text.hashCode(), title, notification.text, image, NOTIFICATION_URL);
                    } catch (RuntimeException e) {
                        Log.e(TAG, "Could not show a notification.", e);
                    }
                }
            } else {
                Log.d(TAG, "No unread notifications.");
            }

            return Result.success();

        } catch (IOException e) {
            Log.w(TAG, "Network error while checking notifications (attempt " + getRunAttemptCount() + ").", e);
            return shouldRetryAttempt(getRunAttemptCount()) ? Result.retry() : Result.failure();
        } catch (Exception e) {
            Log.e(TAG, "Failed to parse notifications page.", e);
            return Result.failure();
        }
    }

    /** One unread entry on the notifications page. */
    @VisibleForTesting
    static final class UnreadNotification {
        /** E.g. "LordLica followed you". */
        final String text;
        /** The other user's avatar; empty when there is none. */
        final String imageUrl;
        @StringRes
        final int titleRes;

        UnreadNotification(String text, String imageUrl, @StringRes int titleRes) {
            this.text = text;
            this.imageUrl = imageUrl;
            this.titleRes = titleRes;
        }
    }

    /**
     * Reads the unread entries off the notifications page. Each entry is a .notification row;
     * unread ones carry an extra "unread" class, which also lights up their indicator dot.
     */
    @VisibleForTesting
    static List<UnreadNotification> parseUnread(Document doc) {
        List<UnreadNotification> notifications = new ArrayList<>();
        for (Element notification : doc.select(".notification.unread")) {
            String text = notification.select(".notification-body p").text();
            if (text.isEmpty()) {
                continue;
            }
            notifications.add(new UnreadNotification(
                    text,
                    notification.select(".avatar img").attr("src"),
                    titleFor(notification.select(".notification-icon i").attr("class"))));
        }
        return notifications;
    }

    /** Picks the notification title from the entry's Font Awesome icon. */
    @VisibleForTesting
    @StringRes
    static int titleFor(String iconClass) {
        List<String> classes = Arrays.asList(iconClass.trim().split("\\s+"));
        if (classes.contains("fa-star")) {
            return R.string.notification_title_badge;
        }
        // Font Awesome 6 renamed fa-user-friends to fa-user-group; the site now uses the new name.
        if (classes.contains("fa-user-group") || classes.contains("fa-user-friends")) {
            return R.string.notification_title_follower;
        }
        if (classes.contains("fa-heart")) {
            return R.string.notification_title_like;
        }
        if (classes.contains("fa-message") || classes.contains("fa-comment")) {
            return R.string.notification_title_comment;
        }
        return R.string.notification_title_default;
    }

}
