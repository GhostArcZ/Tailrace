package com.tailrace.app.ui.browser

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * What the user is asked before a page goes on: whether to trust a certificate, and a site's sign-in.
 * A question belongs to its tab and goes with it: over another tab's page it would look like that
 * page's. Whatever happens, each one is answered exactly once, or its page would wait for ever.
 */
@Stable
internal class PagePrompts {
    /** [host]'s certificate is wrong. [private]: the tab is, whose choices are kept apart. */
    class Certificate(val tab: Long, val private: Boolean, val host: String, @param:StringRes val reason: Int, val proceed: () -> Unit, val cancel: () -> Unit) {
        /** The same question again, from other requests of the page: they get the same answer. */
        internal val same = ArrayList<Certificate>()
    }

    /** [host] wants a name and password. [secure]: they go there encrypted. */
    class SignIn(val tab: Long, val host: String, val realm: String?, val secure: Boolean, val proceed: (String, String) -> Unit, val cancel: () -> Unit)

    var certificate by mutableStateOf<Certificate?>(null)
        private set
    var signIn by mutableStateOf<SignIn?>(null)
        private set

    private var shown: Long? = null

    /** How often a site's sign-in was cancelled in a tab since that was last reloaded by hand. */
    private val refusals = HashMap<Pair<Long, String>, Int>()

    fun ask(question: Certificate) {
        val asked = certificate
        if (question.tab != shown) return question.cancel()
        if (asked != null && asked.host.equals(question.host, ignoreCase = true)) {
            // Asked once for the page and its parts. Something else wrong with it is no part of the question.
            if (asked.reason == question.reason) asked.same += question else question.cancel()
            return
        }
        asked?.refused()
        certificate = question
    }

    private fun Certificate.refused() {
        cancel()
        same.forEach { it.cancel() }
    }

    /** A site that keeps asking after "Cancel" isn't heard any more. */
    fun ask(question: SignIn) {
        signIn?.cancel()
        signIn = question.takeIf { it.tab == shown && (refusals[it.tab to it.host] ?: 0) < MAX_ASKS }
        if (signIn == null) question.cancel()
    }

    /** The user goes on to [Certificate.host], or not. */
    fun answer(trust: Boolean) {
        val question = certificate ?: return
        certificate = null
        if (!trust) return question.refused()
        question.proceed()
        question.same.forEach { it.proceed() }
    }

    fun signIn(name: String, password: String) {
        val question = signIn ?: return
        signIn = null
        question.proceed(name, password)
    }

    fun refuseSignIn() {
        val question = signIn ?: return
        signIn = null
        refusals.merge(question.tab to question.host, 1, Int::plus)
        question.cancel()
    }

    /** [tab] is on screen now (null: none, or no screen any more): nothing another one asked is. */
    fun showing(tab: Long?) {
        shown = tab
        dropUnless({ it.tab == tab }, { it.tab == tab })
    }

    /** [tab] shows a page of [host] now: what another site asked before is out of date. */
    fun pageStarted(tab: Long, host: String?) = dropUnless({ it.tab != tab || it.host == host }, { it.tab != tab || it.host == host })

    /** The user reloads [tab]: its site may ask again. */
    fun reloaded(tab: Long) {
        refusals.keys.removeAll { it.first == tab }
    }

    private fun dropUnless(keepCertificate: (Certificate) -> Boolean, keepSignIn: (SignIn) -> Boolean) {
        certificate?.takeUnless(keepCertificate)?.let {
            certificate = null
            it.refused()
        }
        signIn?.takeUnless(keepSignIn)?.let {
            signIn = null
            it.cancel()
        }
    }

    private companion object {
        const val MAX_ASKS = 2
    }
}
