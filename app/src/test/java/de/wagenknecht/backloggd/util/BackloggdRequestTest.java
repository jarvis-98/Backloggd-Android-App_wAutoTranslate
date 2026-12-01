package de.wagenknecht.backloggd.util;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BackloggdRequestTest {

    @Test
    public void isRetryableStatus_retriesOnlyTransientHttpStatuses() {
        assertTrue(BackloggdRequest.isRetryableStatus(408));
        assertTrue(BackloggdRequest.isRetryableStatus(429));
        assertTrue(BackloggdRequest.isRetryableStatus(500));
        assertTrue(BackloggdRequest.isRetryableStatus(502));
        assertTrue(BackloggdRequest.isRetryableStatus(503));
        assertTrue(BackloggdRequest.isRetryableStatus(504));

        assertFalse(BackloggdRequest.isRetryableStatus(200));
        assertFalse(BackloggdRequest.isRetryableStatus(400));
        assertFalse(BackloggdRequest.isRetryableStatus(401));
        assertFalse(BackloggdRequest.isRetryableStatus(403));
        assertFalse(BackloggdRequest.isRetryableStatus(404));
    }

    @Test
    public void isLoginUrl_recognizesBackloggdLoginPaths() {
        assertTrue(BackloggdRequest.isLoginUrl("https://backloggd.com/login"));
        assertTrue(BackloggdRequest.isLoginUrl("https://backloggd.com/login/"));
        assertTrue(BackloggdRequest.isLoginUrl("https://backloggd.com/login?next=/notifications"));

        assertFalse(BackloggdRequest.isLoginUrl(null));
        assertFalse(BackloggdRequest.isLoginUrl(""));
        assertFalse(BackloggdRequest.isLoginUrl("https://backloggd.com/notifications"));
        assertFalse(BackloggdRequest.isLoginUrl("https://backloggd.com/u/Tysk/"));
    }
}
