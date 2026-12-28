package com.lagradost.cloudstream3.desktop.player.webview

import com.lagradost.common.logging.AppLogger

/** One native surface exists at a time. Retirement reserves it until native teardown returns. */
internal class SurfaceOwnership {
    internal class Ticket(val owner: Any) {
        var opening = true
        var retiring = false
    }

    private var current: Ticket? = null

    @Synchronized fun available(): Boolean = current == null

    @Synchronized fun begin(owner: Any): Ticket? {
        if (current != null) return null
        return Ticket(owner).also { current = it }
    }

    /** Returns true when a successful but cancelled opening must be retired. */
    @Synchronized fun opened(ticket: Ticket, success: Boolean): Boolean {
        check(current === ticket && ticket.opening)
        ticket.opening = false
        if (!success) {
            current = null
            return false
        }
        return ticket.retiring
    }

    @Synchronized fun retire(owner: Any): Ticket? {
        val ticket = current ?: return null
        if (ticket.owner !== owner || ticket.retiring) return null
        ticket.retiring = true
        return ticket.takeUnless { it.opening }
    }

    @Synchronized fun retired(ticket: Ticket) {
        check(current === ticket && ticket.retiring && !ticket.opening)
        current = null
    }

    @Synchronized fun active(owner: Any): Ticket? =
        current?.takeIf { it.owner === owner && !it.opening && !it.retiring }

    @Synchronized fun isActive(ticket: Ticket): Boolean =
        current === ticket && !ticket.opening && !ticket.retiring

    @Synchronized fun runActive(owner: Any, action: (Ticket) -> Unit) {
        active(owner)?.let(action)
    }
}

/**
 * Production player/trailer access to the singleton native bridge. A failed or stale
 * owner cannot mutate or destroy another surface. Native destruction never waits on AWT.
 */
class NativeSurfaceSession {
    companion object {
        private val ownership = SurfaceOwnership()
    }

    fun canOpen(): Boolean = ownership.available()

    fun open(host: Long, width: Int, height: Int): Long {
        val ticket = ownership.begin(this) ?: return 0L
        var handle = 0L
        try {
            handle = NativePlayerBridge.initWebView(host, width, height)
        } finally {
            if (ownership.opened(ticket, handle != 0L)) {
                retireNative(ticket)
                handle = 0L
            }
        }
        return handle
    }

    fun isActive(): Boolean = ownership.active(this) != null

    fun setEventListener(listener: NativePlayerBridge.NativePlayerEventListener) =
        ownership.runActive(this) { ticket ->
            NativePlayerBridge.setEventListener(object : NativePlayerBridge.NativePlayerEventListener {
                override fun onPlayerEvent(type: String, value: String) {
                    if (ownership.isActive(ticket)) listener.onPlayerEvent(type, value)
                }
            })
        }

    fun resizeWebView(width: Int, height: Int) =
        ownership.runActive(this) { NativePlayerBridge.resizeWebView(width, height) }

    fun executeScript(script: String) =
        ownership.runActive(this) { NativePlayerBridge.executeScript(script) }

    fun postMessage(json: String) =
        ownership.runActive(this) { NativePlayerBridge.postMessage(json) }

    fun focusWebView() = ownership.runActive(this) { NativePlayerBridge.focusWebView() }
    fun loadUrl(url: String) = ownership.runActive(this) { NativePlayerBridge.loadUrl(url) }
    fun startMpvSync(handle: Long) = ownership.runActive(this) {
        if (handle != 0L) NativePlayerBridge.startMpvSync(handle)
    }

    fun retire() {
        ownership.retire(this)?.let(::retireNative)
    }

    private fun retireNative(ticket: SurfaceOwnership.Ticket) {
        // Invalidate listeners/commands before the asynchronous native join. A new owner
        // cannot enter until this exact retirement finishes successfully.
        Thread({
            try {
                NativePlayerBridge.setEventListener(null)
                NativePlayerBridge.stopMpvSync()
                NativePlayerBridge.destroyWebView()
                ownership.retired(ticket)
            } catch (failure: Throwable) {
                // A failed teardown must not permit another surface to reuse global state.
                AppLogger.e("Native surface retirement failed; restart the player application", failure)
            }
        }, "orbit-native-surface-retire").apply {
            isDaemon = true
            start()
        }
    }
}
