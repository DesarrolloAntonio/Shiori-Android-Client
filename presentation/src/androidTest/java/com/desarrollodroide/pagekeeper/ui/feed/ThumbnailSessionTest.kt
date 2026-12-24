package com.desarrollodroide.pagekeeper.ui.feed

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.desarrollodroide.pagekeeper.ui.feed.item.BookmarkImageView
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A thumbnail on screen when the session is renewed. Coil does not count a request's headers as a
 * change, so a picture refused with the old token was not asked for again with the new one.
 */
@RunWith(AndroidJUnit4::class)
class ThumbnailSessionTest {

    @get:Rule
    val rule = createComposeRule()

    private lateinit var server: MockWebServer
    private val tokensSeen = CopyOnWriteArrayList<String?>()

    @Before
    fun setUp() {
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path != THUMB) {
                        return MockResponse().setHeader("Content-Type", "text/html").setBody("<!DOCTYPE html>")
                    }
                    tokensSeen += request.getHeader("Authorization")
                    return MockResponse().setResponseCode(302).setHeader("Location", "/?dst=thumb")
                }
            }
            start()
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun aRenewedSessionAsksForTheThumbnailAgain() {
        val url = server.url(THUMB).toString()
        var token by mutableStateOf("expired")
        rule.setContent {
            BookmarkImageView(
                imageUrl = url,
                xSessionId = "",
                token = token,
                modifier = Modifier.size(72.dp),
                contentScale = ContentScale.Crop,
                loadAsThumbnail = true,
            )
        }
        rule.waitUntil(TIMEOUT_MS) { "Bearer expired" in tokensSeen }

        token = "renewed"

        rule.waitUntil(TIMEOUT_MS) { "Bearer renewed" in tokensSeen }
    }

    private companion object {
        const val THUMB = "/bookmark/1/thumb"
        const val TIMEOUT_MS = 5_000L
    }
}
