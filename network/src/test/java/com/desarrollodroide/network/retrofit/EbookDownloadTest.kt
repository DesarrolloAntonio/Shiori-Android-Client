package com.desarrollodroide.network.retrofit

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException

/**
 * What comes back when an ebook is asked for. Shiori (1.7.4 and 1.8.0) answers a dead session with
 * a redirect to its web app, `<root>?dst=<what was asked for>`, and that page is a 200.
 */
class EbookDownloadTest {

    private lateinit var server: MockWebServer
    private var ebookAnswer = MockResponse()
    private var pageAnswer = MockResponse().setBody("<!DOCTYPE html>")

    @BeforeEach
    fun setup() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path == EBOOK) ebookAnswer else pageAnswer
        }
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    private fun fetch() = FileRemoteDataSource(OkHttpClient()).fetchEbook(server.url(EBOOK).toString(), "token")

    private fun redirectTo(location: String) = MockResponse().setResponseCode(302).setHeader("Location", location)

    @Test
    fun `a redirect to Shiori's login reads as an expired session`() {
        ebookAnswer = redirectTo("/?dst=%2Fbookmark%2F1%2Febook")

        assertEquals(SESSION_EXPIRED_MESSAGE, assertThrows<IOException> { fetch() }.message)
    }

    /** A server without its web app has nothing at the place it redirects to. */
    @Test
    fun `the same redirect without a page behind it is still an expired session`() {
        ebookAnswer = redirectTo("/?dst=%2Fbookmark%2F1%2Febook")
        pageAnswer = MockResponse().setResponseCode(404)

        assertEquals(SESSION_EXPIRED_MESSAGE, assertThrows<IOException> { fetch() }.message)
    }

    /** The pair: another login page in front of the server is not Shiori's session to renew. */
    @Test
    fun `a proxy's login page is not an expired session`() {
        ebookAnswer = redirectTo("/authelia/?rd=ebook")

        assertNotEquals(SESSION_EXPIRED_MESSAGE, assertThrows<IOException> { fetch() }.message)
    }

    @Test
    fun `an ebook is returned as it came`() {
        ebookAnswer = MockResponse().setBody("PK-the-book")

        assertArrayEquals("PK-the-book".toByteArray(), fetch())
    }

    private companion object {
        const val EBOOK = "/bookmark/1/ebook"
    }

    /** What the server answers for an ebook it has not made. It was told as "HTTP 404". */
    @Test
    fun `an ebook the server has not made says so`() {
        ebookAnswer = MockResponse().setResponseCode(404)

        assertEquals(
            "The server has no ebook for this bookmark. It may not have been generated yet.",
            assertThrows<IOException> { fetch() }.message,
        )
    }

    /** The pair: any other error keeps its number. */
    @Test
    fun `a server error is told as one`() {
        ebookAnswer = MockResponse().setResponseCode(502)

        assertEquals("Could not download the ebook: HTTP 502", assertThrows<IOException> { fetch() }.message)
    }
}
