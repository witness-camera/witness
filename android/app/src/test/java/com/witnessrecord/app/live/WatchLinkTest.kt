package com.witnessrecord.app.live

import java.net.URLEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchLinkTest {
    private val good = "https://relay.witnesscamera.com/live/abc123#k=KEY&s=SIG&r=REL"

    @Test fun acceptsAnAppLink() {
        assertEquals(good, WatchLink.parse(good))
    }

    @Test fun acceptsTheAppSchemeWithAnEncodedLink() {
        val u = URLEncoder.encode(good, "UTF-8")
        assertEquals(good, WatchLink.parse("witnessrecord://live?u=$u"))
    }

    @Test fun acceptsTheStagingAndConfiguredRelays() {
        val staging = "https://staging.relay.example/live/x#k=1&r=2"
        assertEquals(staging, WatchLink.parse(staging))
        val own = "https://relay.example.org/live/x#k=1&r=2"
        assertNull(WatchLink.parse(own))
        assertEquals(own, WatchLink.parse(own, configuredHost = "relay.example.org"))
    }

    @Test fun rejectsOtherHosts() {
        assertNull(WatchLink.parse("https://evil.example/live/abc#k=1&r=2"))
        assertNull(WatchLink.parse("https://relay.witnesscamera.com.evil.example/live/abc#k=1&r=2"))
        assertNull(WatchLink.parse("witnessrecord://live?u=" + URLEncoder.encode("https://evil.example/live/abc#k=1&r=2", "UTF-8")))
    }

    @Test fun rejectsLinksWithoutTheKeyParts() {
        assertNull(WatchLink.parse("https://relay.witnesscamera.com/live/abc"))
        assertNull(WatchLink.parse("https://relay.witnesscamera.com/live/abc#k=1"))
        assertNull(WatchLink.parse("https://relay.witnesscamera.com/live/abc#r=2"))
    }

    @Test fun rejectsOtherPathsAndSchemes() {
        assertNull(WatchLink.parse("https://relay.witnesscamera.com/v1/session#k=1&r=2"))
        assertNull(WatchLink.parse("https://relay.witnesscamera.com/live/#k=1&r=2"))
        assertNull(WatchLink.parse("https://relay.witnesscamera.com/live/a/b#k=1&r=2"))
        assertNull(WatchLink.parse("http://relay.witnesscamera.com/live/abc#k=1&r=2"))
        assertNull(WatchLink.parse("ftp://relay.witnesscamera.com/live/abc#k=1&r=2"))
    }

    @Test fun localDevelopmentOnlyInDebugBuilds() {
        val local = "http://localhost:8787/live/abc#k=1&r=2"
        assertNull(WatchLink.parse(local))
        assertEquals(local, WatchLink.parse(local, allowDebugHosts = true))
    }

    @Test fun rejectsGarbage() {
        assertNull(WatchLink.parse(null))
        assertNull(WatchLink.parse(""))
        assertNull(WatchLink.parse("not a url"))
        assertNull(WatchLink.parse("witnessrecord://live"))
        assertNull(WatchLink.parse("witnessrecord://live?u=%%%"))
    }
}
