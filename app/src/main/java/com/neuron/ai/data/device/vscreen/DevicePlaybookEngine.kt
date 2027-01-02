package com.neuron.ai.data.device.vscreen

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * High-speed on-device automation state machine ("5-Second Architecture").
 *
 * Replaces 15-20 slow cloud LLM tap-inspect round-trips with a single deterministic
 * Kotlin state machine backed by:
 *   1. Local `ContactsContract` lookup (<30ms) + contact disambiguation guard
 *   2. Warm Virtual Display enforcement (0ms warm / auto-start when idle)
 *   3. Multi-package chooser-free deep-link launch (`-p <pkg> --display <vId>`)
 *   4. Event-driven `NeuronAccessibilityService` `CompletableDeferred` waiters + `ACTION_CLICK`
 *   5. Versioned (`pkg:versionCode`) self-healing selector cache & honest post-condition verification
 */
class DevicePlaybookEngine(
    private val context: Context,
    private val engine: VirtualScreenEngine
) {
    private val appContext = context.applicationContext
    private val selectorPrefs by lazy {
        appContext.getSharedPreferences(SELECTOR_PREFS, Context.MODE_PRIVATE)
    }

    data class ContactCandidate(
        val contactId: Long,
        val displayName: String,
        val rawNumber: String,
        val normalizedDigits: String
    )

    sealed class ContactResolution {
        data class Unique(val candidate: ContactCandidate) : ContactResolution()
        data class Ambiguous(val candidates: List<ContactCandidate>) : ContactResolution()
        data object PermissionDenied : ContactResolution()
        data object NotFound : ContactResolution()
    }

    data class PlaybookResult(
        val ok: Boolean,
        val summary: String,
        val durationMs: Long,
        val path: String
    )

    suspend fun runPlaybook(
        action: String,
        recipient: String? = null,
        message: String? = null,
        query: String? = null,
        packageOverride: String? = null,
        confirmBeforeSend: Boolean = false
    ): PlaybookResult {
        val t0 = SystemClock.elapsedRealtime()
        engine.checkAgentAdmittedExternal("playbook:$action")?.let { refused ->
            return PlaybookResult(false, refused, SystemClock.elapsedRealtime() - t0, "fence")
        }

        return when (action.lowercase().trim()) {
            "send_whatsapp", "whatsapp_send" ->
                runWhatsAppSend(recipient.orEmpty(), message.orEmpty(), packageOverride, confirmBeforeSend, t0)
            "send_sms", "sms_send" ->
                runSmsSend(recipient.orEmpty(), message.orEmpty(), confirmBeforeSend, t0)
            "send_telegram", "telegram_send" ->
                runTelegramOpenOrSend(recipient.orEmpty(), message.orEmpty(), t0)
            "dial_call", "call" ->
                runDialCall(recipient.orEmpty(), t0)
            "open_maps", "maps" ->
                runOpenMaps(query ?: recipient.orEmpty(), t0)
            "open_youtube", "youtube" ->
                runOpenYouTube(query ?: recipient.orEmpty(), t0)
            else ->
                PlaybookResult(false, "Unknown playbook action '$action'.", SystemClock.elapsedRealtime() - t0, "invalid")
        }
    }

    private suspend fun runWhatsAppSend(
        recipient: String,
        message: String,
        packageOverride: String?,
        confirmBeforeSend: Boolean,
        t0: Long
    ): PlaybookResult {
        if (recipient.isBlank()) return PlaybookResult(false, "Missing recipient name or number.", 1L, "args")
        if (message.isBlank()) return PlaybookResult(false, "Missing message text.", 1L, "args")

        val pkg = resolveInstalledPackage(
            listOfNotNull(packageOverride, "com.whatsapp", "com.whatsapp.w4b")
        ) ?: return PlaybookResult(false, "WhatsApp is not installed on this device.", SystemClock.elapsedRealtime() - t0, "pm")

        val display = engine.ensureStarted().getOrElse { err ->
            return PlaybookResult(false, err.message ?: "Virtual Screen could not be started.", SystemClock.elapsedRealtime() - t0, "vscreen")
        }
        if (!display.shellOwned) {
            return PlaybookResult(false, "Virtual Display #${display.displayId} is not shell-owned.", SystemClock.elapsedRealtime() - t0, "vscreen")
        }
        val a11yReady = engine.ensureAccessibilityConnectedInternal()
        val a11y = NeuronAccessibilityService.getInstance()

        val contactRes = resolveContactForRecipient(recipient)
        if (contactRes is ContactResolution.Ambiguous) {
            val listText = contactRes.candidates.joinToString("\n") {
                "- ${it.displayName}: ${it.rawNumber}"
            }
            return PlaybookResult(
                ok = false,
                summary = "Multiple contacts match '$recipient'. Ask the user which contact to message before sending:\n$listText",
                durationMs = SystemClock.elapsedRealtime() - t0,
                path = "contact_disambiguate"
            )
        }

        val verCode = packageVersionCode(pkg)
        val entrySelectors = getSelectors(pkg, verCode, "entry_id", listOf("entry", "$pkg:id/entry"))
        val sendSelectors = getSelectors(pkg, verCode, "send_id", listOf("send", "$pkg:id/send"))
        val searchBtnSelectors = getSelectors(pkg, verCode, "search_btn_id", listOf("menuitem_search", "search_action_bar", "$pkg:id/menuitem_search"))
        val searchBoxSelectors = getSelectors(pkg, verCode, "search_box_id", listOf("search_src_text", "$pkg:id/search_src_text"))

        // Tier-0 Fast-Path: ContactsContract + Deep-Link directly into chat on Virtual Display
        if (contactRes is ContactResolution.Unique && contactRes.candidate.normalizedDigits.length >= 7) {
            val digits = contactRes.candidate.normalizedDigits
            val encodedText = Uri.encode(message)
            val deepLinkUrl = "https://api.whatsapp.com/send?phone=$digits&text=$encodedText"
            val cmd = "am start -W --display ${display.displayId} --windowingMode 1 -f 0x18000000 " +
                "-a android.intent.action.VIEW -p ${shellQuote(pkg)} -d ${shellQuote(deepLinkUrl)}"
            val (code, out) = engine.runShellCommand(cmd, 12_000L)
            if (code == 0 && !out.contains("Error:", ignoreCase = true) && a11yReady && a11y != null) {
                val frameConv: (android.graphics.Rect) -> android.graphics.Rect = { r -> display.toFrame(r) }

                // Concurrently watch for either pre-filled composer (entry/send) OR invalid-number error dialog
                var errorMessage: String? = null
                var readyComposer = false
                a11y.awaitConditionOnDisplay(display.displayId, 4_200L) {
                    val dialogMsg = a11y.findFirstMatchOnDisplay(
                        displayId = display.displayId,
                        resourceIds = listOf("android:id/message"),
                        toFrame = frameConv
                    )?.element?.text.orEmpty()
                    if (dialogMsg.contains("WhatsApp", ignoreCase = true) ||
                        dialogMsg.contains("phone number", ignoreCase = true) ||
                        dialogMsg.contains("isn't", ignoreCase = true)
                    ) {
                        errorMessage = dialogMsg
                        return@awaitConditionOnDisplay true
                    }
                    val sendHit = a11y.findFirstMatchOnDisplay(display.displayId, resourceIds = sendSelectors, toFrame = frameConv)
                    val entryHit = a11y.findFirstMatchOnDisplay(display.displayId, resourceIds = entrySelectors, editableOnly = true, toFrame = frameConv)
                    if (sendHit != null || entryHit != null) {
                        readyComposer = true
                        return@awaitConditionOnDisplay true
                    }
                    false
                }

                if (errorMessage != null) {
                    val dt = SystemClock.elapsedRealtime() - t0
                    engine.recordMetric("playbook:send_whatsapp", recipient, t0, false, "deeplink_guard", errorMessage!!)
                    return PlaybookResult(false, "WhatsApp refused number for '${contactRes.candidate.displayName}': $errorMessage", dt, "deeplink_guard")
                }

                if (readyComposer) {
                    // Ensure message text is in composer if deep-link pre-fill didn't populate it yet
                    val sendBefore = a11y.findFirstMatchOnDisplay(display.displayId, resourceIds = sendSelectors, toFrame = frameConv)
                    if (sendBefore == null) {
                        val entryHit = a11y.findFirstMatchOnDisplay(display.displayId, resourceIds = entrySelectors, editableOnly = true, toFrame = frameConv)
                        if (entryHit != null) {
                            a11y.performSetTextOnDisplay(display.displayId, entryHit.element, message)
                            saveSelfHealedSelector(pkg, verCode, "entry_id", entryHit.element.resourceId)
                        }
                    }

                    if (confirmBeforeSend) {
                        val dt = SystemClock.elapsedRealtime() - t0
                        return PlaybookResult(
                            true,
                            "Opened WhatsApp chat with ${contactRes.candidate.displayName} (${contactRes.candidate.rawNumber}) on Virtual Display #${display.displayId} and drafted '$message' (waiting for user confirmation before Send).",
                            dt,
                            "deeplink_draft"
                        )
                    }

                    val sendTarget = a11y.awaitNodeOnDisplay(
                        displayId = display.displayId,
                        resourceIds = sendSelectors,
                        textQueries = listOf("Send"),
                        timeoutMs = 1_600L,
                        toFrame = frameConv
                    )
                    if (sendTarget != null) {
                        saveSelfHealedSelector(pkg, verCode, "send_id", sendTarget.element.resourceId)
                        val clicked = clickNodeOrBinder(display, sendTarget)
                        if (clicked) {
                            // Honest verification: wait until Send button becomes GONE (message handed off to chat list)
                            val sendCleared = a11y.awaitConditionOnDisplay(display.displayId, 1_400L) {
                                a11y.findFirstMatchOnDisplay(
                                    displayId = display.displayId,
                                    resourceIds = sendSelectors,
                                    toFrame = frameConv
                                ) == null
                            }
                            engine.invalidateDisplayCacheExternal(display.displayId)
                            val dt = SystemClock.elapsedRealtime() - t0
                            if (sendCleared) {
                                engine.recordMetric("playbook:send_whatsapp", contactRes.candidate.displayName, t0, true, "deeplink_a11y", "Sent cleanly in ${dt}ms", uiChanged = true)
                                return PlaybookResult(
                                    ok = true,
                                    summary = "Sent WhatsApp message to ${contactRes.candidate.displayName} on Virtual Display #${display.displayId} in ${dt}ms (verified send button cleared).",
                                    durationMs = dt,
                                    path = "deeplink_a11y"
                                )
                            } else {
                                engine.recordMetric("playbook:send_whatsapp", contactRes.candidate.displayName, t0, false, "verify_send", "Send button stayed active after tap")
                                return PlaybookResult(
                                    ok = false,
                                    summary = "Tapped Send on Virtual Display #${display.displayId}, but Send button remained visible (message may not have dispatched).",
                                    durationMs = dt,
                                    path = "verify_send"
                                )
                            }
                        }
                    }
                }
            }
        }

        // Tier-1 Fast In-Process UI State Machine (works even when READ_CONTACTS is missing or contact isn't in phonebook!)
        if (!a11yReady || a11y == null) {
            val permNote = if (contactRes is ContactResolution.PermissionDenied) {
                " Grant Contacts permission (READ_CONTACTS) for instant deep-link messaging, and enable Neuron Accessibility Service in Device Control Telemetry."
            } else {
                " Enable Neuron Accessibility Service in Device Control Telemetry for fast in-app automation."
            }
            return PlaybookResult(false, "Cannot run fast WhatsApp playbook without Accessibility Service.$permNote", SystemClock.elapsedRealtime() - t0, "a11y_missing")
        }

        val frameConv: (android.graphics.Rect) -> android.graphics.Rect = { r -> display.toFrame(r) }
        val launchRes = engine.launchApp(pkg, target = "virtual", mode = "root")
        if (!launchRes.ok) {
            return PlaybookResult(false, launchRes.message, SystemClock.elapsedRealtime() - t0, "launch_fail")
        }

        // Step 1: Click Search on WhatsApp Home
        val searchBtn = a11y.awaitNodeOnDisplay(
            displayId = display.displayId,
            resourceIds = searchBtnSelectors,
            textQueries = listOf("Search"),
            timeoutMs = 2_200L,
            toFrame = frameConv
        ) ?: return PlaybookResult(
            false,
            if (contactRes is ContactResolution.PermissionDenied) {
                "WhatsApp opened on Virtual Display #${display.displayId}, but Search bar wasn't visible and READ_CONTACTS permission is not granted."
            } else {
                "Could not locate WhatsApp Search button on Virtual Display #${display.displayId}."
            },
            SystemClock.elapsedRealtime() - t0,
            "ui_search_missing"
        )
        saveSelfHealedSelector(pkg, verCode, "search_btn_id", searchBtn.element.resourceId)
        if (!clickNodeOrBinder(display, searchBtn)) {
            return PlaybookResult(false, "Failed clicking WhatsApp Search button.", SystemClock.elapsedRealtime() - t0, "ui_search_click")
        }

        // Step 2: Locate Search input and enter recipient name
        val searchBox = a11y.awaitNodeOnDisplay(
            displayId = display.displayId,
            resourceIds = searchBoxSelectors,
            textQueries = listOf("Search…", "Ask Meta AI or Search", "Search"),
            editableOnly = true,
            timeoutMs = 1_800L,
            toFrame = frameConv
        ) ?: a11y.awaitNodeOnDisplay(display.displayId, editableOnly = true, timeoutMs = 800L, toFrame = frameConv)
            ?: return PlaybookResult(false, "WhatsApp search input did not appear.", SystemClock.elapsedRealtime() - t0, "ui_search_box")

        saveSelfHealedSelector(pkg, verCode, "search_box_id", searchBox.element.resourceId)
        a11y.performSetTextOnDisplay(display.displayId, searchBox.element, recipient)

        // Step 3: Event-wait for matching chat row (that is NOT the search EditText itself!)
        val rowHit = a11y.awaitNodeOnDisplay(
            displayId = display.displayId,
            resourceIds = listOf("conversations_row_contact_name", "contactpicker_row_name"),
            timeoutMs = 2_400L,
            toFrame = frameConv
        ) ?: run {
            var matched: NeuronAccessibilityService.NodeMatch? = null
            a11y.awaitConditionOnDisplay(display.displayId, 1_500L) {
                val snap = a11y.snapshotForDisplay(display.displayId, display.width, display.height, pkg, null, display.version, toFrame = frameConv)
                val cand = snap?.elements?.firstOrNull { el ->
                    !el.editable &&
                        !el.resourceId.contains("search", ignoreCase = true) &&
                        el.bounds.top > 220 &&
                        (el.text.contains(recipient, ignoreCase = true) || el.contentDesc.contains(recipient, ignoreCase = true))
                }
                if (cand != null) {
                    val direct = a11y.findFirstMatchOnDisplay(display.displayId, textQueries = listOf(cand.text), toFrame = frameConv)
                    if (direct != null && !direct.element.editable) {
                        matched = direct
                        return@awaitConditionOnDisplay true
                    }
                }
                false
            }
            matched
        } ?: return PlaybookResult(
            false,
            "No WhatsApp chat result matched '$recipient' inside WhatsApp Search on Virtual Display #${display.displayId}.",
            SystemClock.elapsedRealtime() - t0,
            "ui_contact_not_found"
        )

        if (!clickNodeOrBinder(display, rowHit)) {
            return PlaybookResult(false, "Could not open chat row for '$recipient'.", SystemClock.elapsedRealtime() - t0, "ui_contact_click")
        }

        // Step 4: Wait for composer EditText & type message
        val entryBox = a11y.awaitNodeOnDisplay(
            displayId = display.displayId,
            resourceIds = entrySelectors,
            textQueries = listOf("Message", "Type a message"),
            editableOnly = true,
            timeoutMs = 2_400L,
            toFrame = frameConv
        ) ?: return PlaybookResult(false, "Chat composer did not open on Virtual Display #${display.displayId}.", SystemClock.elapsedRealtime() - t0, "ui_composer_missing")

        saveSelfHealedSelector(pkg, verCode, "entry_id", entryBox.element.resourceId)
        a11y.performSetTextOnDisplay(display.displayId, entryBox.element, message)

        if (confirmBeforeSend) {
            val dt = SystemClock.elapsedRealtime() - t0
            return PlaybookResult(true, "Opened WhatsApp chat for '$recipient' and drafted '$message' on Virtual Display #${display.displayId}.", dt, "ui_draft")
        }

        // Step 5: Wait for inflated ViewStub Send button (`app:id/send`), click, verify GONE
        val sendBtn = a11y.awaitNodeOnDisplay(
            displayId = display.displayId,
            resourceIds = sendSelectors,
            textQueries = listOf("Send"),
            timeoutMs = 1_800L,
            toFrame = frameConv
        ) ?: return PlaybookResult(false, "WhatsApp Send button did not appear after entering text.", SystemClock.elapsedRealtime() - t0, "ui_send_missing")

        saveSelfHealedSelector(pkg, verCode, "send_id", sendBtn.element.resourceId)
        clickNodeOrBinder(display, sendBtn)

        val cleared = a11y.awaitConditionOnDisplay(display.displayId, 1_400L) {
            a11y.findFirstMatchOnDisplay(display.displayId, resourceIds = sendSelectors, toFrame = frameConv) == null
        }
        engine.invalidateDisplayCacheExternal(display.displayId)
        val dt = SystemClock.elapsedRealtime() - t0
        engine.recordMetric("playbook:send_whatsapp", recipient, t0, cleared, "ui_state_machine", if (cleared) "Sent via Tier-1 UI state machine" else "Send remained visible", uiChanged = cleared)
        return PlaybookResult(
            ok = cleared,
            summary = if (cleared) {
                "Sent WhatsApp message to '$recipient' on Virtual Display #${display.displayId} in ${dt}ms."
            } else {
                "Typed '$message' and clicked Send, but Send button stayed visible on Virtual Display #${display.displayId}."
            },
            durationMs = dt,
            path = "ui_state_machine"
        )
    }

    private suspend fun runSmsSend(recipient: String, message: String, confirmBeforeSend: Boolean, t0: Long): PlaybookResult {
        if (recipient.isBlank() || message.isBlank()) {
            return PlaybookResult(false, "Missing recipient or message for SMS.", 1L, "args")
        }
        val display = engine.ensureStarted().getOrElse { err ->
            return PlaybookResult(false, err.message ?: "Virtual Screen unavailable.", SystemClock.elapsedRealtime() - t0, "vscreen")
        }
        val resolved = resolveContactForRecipient(recipient)
        if (resolved is ContactResolution.Ambiguous) {
            return PlaybookResult(
                false,
                "Multiple contacts matched '$recipient':\n" + resolved.candidates.joinToString("\n") { "- ${it.displayName}: ${it.rawNumber}" },
                SystemClock.elapsedRealtime() - t0,
                "contact_disambiguate"
            )
        }
        val targetNumber = when (resolved) {
            is ContactResolution.Unique -> resolved.candidate.rawNumber
            else -> recipient.trim()
        }
        val smsUri = "smsto:${Uri.encode(targetNumber)}"
        val cmd = "am start -W --display ${display.displayId} --windowingMode 1 -f 0x18000000 " +
            "-a android.intent.action.SENDTO -d ${shellQuote(smsUri)} --es sms_body ${shellQuote(message)}"
        val (code, out) = engine.runShellCommand(cmd, 10_000L)
        if (code != 0) {
            return PlaybookResult(false, "Could not open SMS composer: $out", SystemClock.elapsedRealtime() - t0, "shell_am")
        }
        if (confirmBeforeSend) {
            val dt = SystemClock.elapsedRealtime() - t0
            return PlaybookResult(true, "Opened SMS draft to $targetNumber on Virtual Display #${display.displayId} in ${dt}ms.", dt, "sms_draft")
        }
        val a11y = NeuronAccessibilityService.getInstance()
        if (a11y != null) {
            val frameConv: (android.graphics.Rect) -> android.graphics.Rect = { r -> display.toFrame(r) }
            val sendBtn = a11y.awaitNodeOnDisplay(
                displayId = display.displayId,
                resourceIds = listOf("send_message_button_icon", "send_button"),
                textQueries = listOf("Send", "SMS"),
                clickableOnly = true,
                timeoutMs = 2_400L,
                toFrame = frameConv
            )
            if (sendBtn != null && clickNodeOrBinder(display, sendBtn)) {
                val dt = SystemClock.elapsedRealtime() - t0
                engine.invalidateDisplayCacheExternal(display.displayId)
                return PlaybookResult(true, "Sent SMS to $targetNumber on Virtual Display #${display.displayId} in ${dt}ms.", dt, "sms_a11y")
            }
        }
        val dt = SystemClock.elapsedRealtime() - t0
        return PlaybookResult(true, "Opened SMS composer to $targetNumber with body pre-filled on Virtual Display #${display.displayId} (${dt}ms).", dt, "sms_opened")
    }

    private suspend fun runTelegramOpenOrSend(recipient: String, message: String, t0: Long): PlaybookResult {
        val pkg = resolveInstalledPackage(listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"))
            ?: return PlaybookResult(false, "Telegram is not installed.", SystemClock.elapsedRealtime() - t0, "pm")
        val display = engine.ensureStarted().getOrElse { err ->
            return PlaybookResult(false, err.message ?: "Virtual Screen unavailable.", SystemClock.elapsedRealtime() - t0, "vscreen")
        }
        val cleanUser = recipient.trim().removePrefix("@")
        val res = if (cleanUser.isNotBlank() && !cleanUser.contains(' ') && !cleanUser.first().isDigit()) {
            val url = "https://t.me/${Uri.encode(cleanUser)}"
            engine.runShellCommand("am start -W --display ${display.displayId} --windowingMode 1 -f 0x18000000 -a android.intent.action.VIEW -p ${shellQuote(pkg)} -d ${shellQuote(url)}", 10_000L)
        } else {
            val launch = engine.launchApp(pkg, target = "virtual", mode = "root")
            (if (launch.ok) 0 else 1) to launch.message
        }
        val a11y = NeuronAccessibilityService.getInstance()
        if (res.first == 0 && message.isNotBlank() && a11y != null) {
            val frameConv: (android.graphics.Rect) -> android.graphics.Rect = { r -> display.toFrame(r) }
            val input = a11y.awaitNodeOnDisplay(display.displayId, editableOnly = true, timeoutMs = 2_400L, toFrame = frameConv)
            if (input != null) {
                a11y.performSetTextOnDisplay(display.displayId, input.element, message)
                val sendBtn = a11y.awaitNodeOnDisplay(display.displayId, textQueries = listOf("Send"), clickableOnly = true, timeoutMs = 1_200L, toFrame = frameConv)
                if (sendBtn != null) clickNodeOrBinder(display, sendBtn)
            }
        }
        val dt = SystemClock.elapsedRealtime() - t0
        return PlaybookResult(res.first == 0, if (res.first == 0) "Executed Telegram workflow for '$recipient' on Virtual Display #${display.displayId} in ${dt}ms." else res.second, dt, "telegram")
    }

    private suspend fun runDialCall(recipient: String, t0: Long): PlaybookResult {
        val resolved = resolveContactForRecipient(recipient)
        if (resolved is ContactResolution.Ambiguous) {
            return PlaybookResult(
                false,
                "Multiple contacts matched '$recipient':\n" + resolved.candidates.joinToString("\n") { "- ${it.displayName}: ${it.rawNumber}" },
                SystemClock.elapsedRealtime() - t0,
                "contact_disambiguate"
            )
        }
        val num = when (resolved) {
            is ContactResolution.Unique -> resolved.candidate.rawNumber
            else -> recipient.trim()
        }
        val telUri = "tel:${Uri.encode(num)}"
        val (code, out) = engine.runShellCommand("am start -a android.intent.action.DIAL -d ${shellQuote(telUri)}", 8_000L)
        val dt = SystemClock.elapsedRealtime() - t0
        return PlaybookResult(code == 0, if (code == 0) "Opened dialer with $num (${dt}ms)." else out, dt, "dial")
    }

    private suspend fun runOpenMaps(query: String, t0: Long): PlaybookResult {
        if (query.isBlank()) return PlaybookResult(false, "Missing maps destination query.", 1L, "args")
        val display = engine.ensureStarted().getOrElse { err ->
            return PlaybookResult(false, err.message ?: "Virtual Screen unavailable.", SystemClock.elapsedRealtime() - t0, "vscreen")
        }
        val pkg = resolveInstalledPackage(listOf("com.google.android.apps.maps"))
        val pkgFlag = if (pkg != null) "-p ${shellQuote(pkg)} " else ""
        val geoUri = "geo:0,0?q=${Uri.encode(query)}"
        val (code, out) = engine.runShellCommand(
            "am start -W --display ${display.displayId} --windowingMode 1 -f 0x18000000 -a android.intent.action.VIEW $pkgFlag-d ${shellQuote(geoUri)}",
            10_000L
        )
        val dt = SystemClock.elapsedRealtime() - t0
        return PlaybookResult(code == 0, if (code == 0) "Opened Maps for '$query' on Virtual Display #${display.displayId} in ${dt}ms." else out, dt, "maps")
    }

    private suspend fun runOpenYouTube(query: String, t0: Long): PlaybookResult {
        if (query.isBlank()) return PlaybookResult(false, "Missing YouTube search query.", 1L, "args")
        val display = engine.ensureStarted().getOrElse { err ->
            return PlaybookResult(false, err.message ?: "Virtual Screen unavailable.", SystemClock.elapsedRealtime() - t0, "vscreen")
        }
        val pkg = resolveInstalledPackage(listOf("com.google.android.youtube"))
        val pkgFlag = if (pkg != null) "-p ${shellQuote(pkg)} " else ""
        val ytUri = "https://www.youtube.com/results?search_query=${Uri.encode(query)}"
        val (code, out) = engine.runShellCommand(
            "am start -W --display ${display.displayId} --windowingMode 1 -f 0x18000000 -a android.intent.action.VIEW $pkgFlag-d ${shellQuote(ytUri)}",
            10_000L
        )
        val dt = SystemClock.elapsedRealtime() - t0
        return PlaybookResult(code == 0, if (code == 0) "Opened YouTube search '$query' on Virtual Display #${display.displayId} in ${dt}ms." else out, dt, "youtube")
    }

    private suspend fun clickNodeOrBinder(display: VScreenDisplay, target: NeuronAccessibilityService.NodeMatch): Boolean {
        val a11y = NeuronAccessibilityService.getInstance()
        if (a11y != null && a11y.clickNode(target.node)) {
            return true
        }
        val (ok, _, _) = engine.sendDragInternal(
            displayId = display.displayId,
            display = display,
            x1 = target.element.bounds.centerX,
            y1 = target.element.bounds.centerY,
            x2 = target.element.bounds.centerX,
            y2 = target.element.bounds.centerY,
            durationMs = 0,
            holdMs = engine.state.value.config.speedProfile.tapHoldMs
        )
        return ok
    }

    private fun resolveContactForRecipient(recipient: String): ContactResolution {
        val directDigits = normalizePhoneDigits(recipient)
        if (looksLikePhoneNumber(recipient) && directDigits.length >= 7) {
            return ContactResolution.Unique(
                ContactCandidate(0L, recipient.trim(), recipient.trim(), directDigits)
            )
        }
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ContactResolution.PermissionDenied
        }
        val q = recipient.trim()
        val found = ArrayList<ContactCandidate>()
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$q%"),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { c ->
                while (c.moveToNext() && found.size < 25) {
                    val cid = c.getLong(0)
                    val name = c.getString(1).orEmpty().trim()
                    val num = c.getString(2).orEmpty().trim()
                    val digits = normalizePhoneDigits(num)
                    if (name.isNotBlank() && digits.length >= 7) {
                        found += ContactCandidate(cid, name, num, digits)
                    }
                }
            }
        }
        return disambiguateContacts(q, found)
    }

    private fun resolveInstalledPackage(candidates: List<String>): String? {
        val pm = appContext.packageManager
        return candidates.firstOrNull { pkg ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
                true
            }.getOrDefault(false)
        }
    }

    private fun packageVersionCode(pkg: String): Long {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(pkg, 0)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        }.getOrDefault(0L)
    }

    private fun getSelectors(pkg: String, versionCode: Long, role: String, defaults: List<String>): List<String> {
        val raw = selectorPrefs.getString("$pkg:$versionCode:$role", null)
            ?.takeIf { it.isNotBlank() } ?: return defaults
        val parsed = runCatching { JSONObject(raw).optString("id").takeIf { it.isNotBlank() } }.getOrNull()
        return if (parsed != null) (listOf(parsed) + defaults).distinct() else defaults
    }

    private fun saveSelfHealedSelector(pkg: String, versionCode: Long, role: String, resourceId: String) {
        if (resourceId.isBlank()) return
        val json = JSONObject().put("id", resourceId).toString()
        selectorPrefs.edit().putString("$pkg:$versionCode:$role", json).apply()
    }

    companion object {
        private const val SELECTOR_PREFS = "neuron_vscreen_playbooks"

        internal fun looksLikePhoneNumber(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            return trimmed.all { it.isDigit() || it in setOf('+', '-', ' ', '(', ')') } &&
                trimmed.count { it.isDigit() } >= 7
        }

        internal fun normalizePhoneDigits(raw: String): String {
            val digits = raw.filter { it.isDigit() }
            if (digits.isEmpty()) return ""
            return when {
                digits.length == 10 && raw.trim().startsWith("+") -> digits
                digits.startsWith("00") && digits.length > 10 -> digits.drop(2)
                digits.startsWith("0") && digits.length == 11 -> digits.drop(1)
                else -> digits
            }
        }

        internal fun disambiguateContacts(query: String, rawCandidates: List<ContactCandidate>): ContactResolution {
            val deduped = rawCandidates.distinctBy { it.normalizedDigits }
            if (deduped.isEmpty()) return ContactResolution.NotFound
            if (deduped.size == 1) return ContactResolution.Unique(deduped.first())

            val exactMatches = deduped.filter { it.displayName.equals(query.trim(), ignoreCase = true) }
            if (exactMatches.size == 1) return ContactResolution.Unique(exactMatches.first())
            if (exactMatches.size > 1) {
                val distinctContacts = exactMatches.distinctBy { it.contactId }
                return if (distinctContacts.size == 1) ContactResolution.Unique(exactMatches.first())
                else ContactResolution.Ambiguous(exactMatches.take(5))
            }

            val distinctContacts = deduped.distinctBy { it.contactId }
            return if (distinctContacts.size == 1) ContactResolution.Unique(deduped.first())
            else ContactResolution.Ambiguous(deduped.take(5))
        }

        private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
    }
}
