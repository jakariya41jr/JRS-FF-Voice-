package com.example

import com.example.auth.AuthSocialButton
import com.example.auth.DynamicLinkResolver
import com.example.auth.DynamicLinks
import com.example.auth.LinkTapOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicLinkResolverTest {

    @Test
    fun authSocialButtons_areAlwaysVisibleEvenWhenUrlsAreNullOrInvalid() {
        assertTrue(DynamicLinkResolver.isButtonAlwaysVisible(AuthSocialButton.GET_KEY))
        assertTrue(DynamicLinkResolver.isButtonAlwaysVisible(AuthSocialButton.YOUTUBE))
        assertTrue(DynamicLinkResolver.isButtonAlwaysVisible(AuthSocialButton.TELEGRAM))
        assertEquals(
            listOf(
                AuthSocialButton.GET_KEY,
                AuthSocialButton.YOUTUBE,
                AuthSocialButton.TELEGRAM
            ),
            DynamicLinkResolver.permanentlyVisibleButtons
        )

        val emptyLinks = DynamicLinks(
            youtubeUrl = null,
            telegramUrl = "javascript:alert(1)",
            getKeyUrl = "http://insecure.example.com"
        )
        assertTrue(DynamicLinkResolver.resolveTap(AuthSocialButton.GET_KEY, emptyLinks) is LinkTapOutcome.Unavailable)
        assertTrue(DynamicLinkResolver.resolveTap(AuthSocialButton.YOUTUBE, emptyLinks) is LinkTapOutcome.Unavailable)
        assertTrue(DynamicLinkResolver.resolveTap(AuthSocialButton.TELEGRAM, emptyLinks) is LinkTapOutcome.Unavailable)
    }

    @Test
    fun mergeWithCache_preservesLastKnownGoodUrlsWhenOfflineOrPartial() {
        val cached = DynamicLinks(
            youtubeUrl = "https://youtube.com/@cached",
            telegramUrl = "https://t.me/cached",
            websiteUrl = "https://example.com/cached",
            getKeyUrl = "https://portal.example.com/key"
        )

        val offlineResult = DynamicLinkResolver.mergeWithCache(cached = cached, fresh = null)
        assertEquals(cached, offlineResult)

        val partialRefresh = DynamicLinks(
            youtubeUrl = "https://youtube.com/@fresh",
            telegramUrl = "http://invalid.example.com",
            websiteUrl = null,
            getKeyUrl = ""
        )
        val merged = DynamicLinkResolver.mergeWithCache(cached = cached, fresh = partialRefresh)
        assertEquals("https://youtube.com/@fresh", merged.youtubeUrl)
        assertEquals("https://t.me/cached", merged.telegramUrl)
        assertEquals("https://example.com/cached", merged.websiteUrl)
        assertEquals("https://portal.example.com/key", merged.getKeyUrl)
    }

    @Test
    fun resolveTap_opensValidHttpsUrlAndReturnsNonBlockingMessageOtherwise() {
        val links = DynamicLinks(
            youtubeUrl = "https://youtube.com/@jrsff",
            telegramUrl = null,
            getKeyUrl = "HTTPS://portal.example.com/get"
        )

        assertEquals(
            LinkTapOutcome.OpenUrl("https://portal.example.com/get"),
            DynamicLinkResolver.resolveTap(AuthSocialButton.GET_KEY, links)
        )
        assertEquals(
            LinkTapOutcome.OpenUrl("https://youtube.com/@jrsff"),
            DynamicLinkResolver.resolveTap(AuthSocialButton.YOUTUBE, links)
        )
        assertEquals(
            LinkTapOutcome.Unavailable(DynamicLinkResolver.UNAVAILABLE_TELEGRAM_MESSAGE),
            DynamicLinkResolver.resolveTap(AuthSocialButton.TELEGRAM, links)
        )
    }
}
