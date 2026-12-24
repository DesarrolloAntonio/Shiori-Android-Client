package com.desarrollodroide.model

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.TimeZone

/** A bookmark made on this device, before the server has seen it. */
class NewBookmarkTest {

    private val zone = TimeZone.getDefault()

    @AfterEach
    fun tearDown() = TimeZone.setDefault(zone)

    /**
     * It took the phone's own time, and the card reads every time as the server's, in UTC: saved
     * near midnight, it showed the wrong day until it uploaded.
     */
    @Test
    fun `a new bookmark is dated in UTC whatever the device's zone`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"))

        val bookmark = Bookmark(
            url = "https://example.com", tags = emptyList(), public = 0,
            createArchive = false, createEbook = false, title = "Example",
        )

        listOf(bookmark.createAt, bookmark.modified).forEach { written ->
            val age = Duration.between(LocalDateTime.parse(written, SERVER_TIMESTAMP), LocalDateTime.now(ZoneOffset.UTC))
            assertTrue(age.abs() < Duration.ofMinutes(1), "$written is not now in UTC")
        }
    }
}
