package com.tailrace.app.ui.browser

import com.tailrace.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PagePromptsTest {
    private val prompts = PagePrompts().apply { showing(1) }
    private val said = mutableListOf<String>()

    private fun certificate(tab: Long, host: String = "a.example") =
        PagePrompts.Certificate(tab, false, host, R.string.ssl_invalid, proceed = { said += "go $host" }, cancel = { said += "stop $host" })

    private fun signIn(tab: Long, host: String = "a.example") =
        PagePrompts.SignIn(tab, host, null, true, proceed = { name, _ -> said += "$name at $host" }, cancel = { said += "stop $host" })

    @Test
    fun `a question goes with its tab, answered no`() {
        prompts.ask(certificate(1))
        prompts.ask(signIn(1, "b.example"))
        prompts.showing(2)
        assertNull(prompts.certificate)
        assertNull(prompts.signIn)
        assertEquals(listOf("stop a.example", "stop b.example"), said)
    }

    @Test
    fun `a tab that isn't on screen may not ask`() {
        prompts.ask(certificate(2))
        prompts.ask(signIn(2))
        assertNull(prompts.certificate)
        assertNull(prompts.signIn)
        assertEquals(2, said.size)
    }

    @Test
    fun `each question is answered once`() {
        prompts.ask(certificate(1))
        prompts.answer(trust = true)
        prompts.answer(trust = false)
        prompts.showing(null)
        assertEquals(listOf("go a.example"), said)
    }

    @Test
    fun `the same question of several requests is asked once, and answers all`() {
        prompts.ask(certificate(1))
        prompts.ask(certificate(1, "A.example"))
        assertEquals(emptyList<String>(), said)
        prompts.answer(trust = true)
        assertEquals(listOf("go a.example", "go A.example"), said)
        assertNull(prompts.certificate)

        said.clear()
        prompts.ask(certificate(1))
        prompts.ask(certificate(1))
        prompts.ask(certificate(1, "b.example"))
        assertEquals("another site's takes its place", listOf("stop a.example", "stop a.example"), said)
        assertEquals("b.example", prompts.certificate?.host)
    }

    @Test
    fun `only the page's own site may ask, or that of the one being loaded`() {
        val page = PageState(null)
        assertFalse("nothing is loading", page.asks("a.example", null))
        page.next = "https://a.example/login"
        assertTrue(page.asks("a.example", null))
        assertFalse(page.asks("ads.example", null))
        assertFalse(page.asks("ads.example", "https://b.example/"))
        assertTrue(page.asks("a.example", "https://b.example/"))
        assertTrue(page.asks("B.example", "https://b.example/"))
    }

    @Test
    fun `another site's page takes the question away, the same site's keeps it`() {
        prompts.ask(signIn(1))
        prompts.pageStarted(1, "a.example")
        assertNotNull(prompts.signIn)
        prompts.pageStarted(1, "b.example")
        assertNull(prompts.signIn)
    }

    @Test
    fun `a site refused twice isn't heard until the user reloads`() {
        repeat(2) {
            prompts.ask(signIn(1))
            prompts.refuseSignIn()
        }
        prompts.ask(signIn(1))
        assertNull(prompts.signIn)
        prompts.reloaded(1)
        prompts.ask(signIn(1))
        assertNotNull(prompts.signIn)
    }
}
