package io.ytlink.core

import org.junit.Assert.assertEquals
import org.junit.Test

class YouTubeUrlResolverTest {
    @Test fun watch() {
        assertEquals("dQw4w9WgXcQ", YouTubeUrlResolver.resolve("https://www.youtube.com/watch?v=dQw4w9WgXcQ").videoId)
    }
    @Test fun shortLink() {
        assertEquals("dQw4w9WgXcQ", YouTubeUrlResolver.resolve("https://youtu.be/dQw4w9WgXcQ?t=43").videoId)
    }
    @Test fun shorts() {
        assertEquals("dQw4w9WgXcQ", YouTubeUrlResolver.resolve("https://www.youtube.com/shorts/dQw4w9WgXcQ").videoId)
    }
    @Test fun embed() {
        assertEquals("dQw4w9WgXcQ", YouTubeUrlResolver.resolve("https://www.youtube.com/embed/dQw4w9WgXcQ").videoId)
    }
    @Test fun rawId() {
        assertEquals("dQw4w9WgXcQ", YouTubeUrlResolver.resolve("dQw4w9WgXcQ").videoId)
    }
}
