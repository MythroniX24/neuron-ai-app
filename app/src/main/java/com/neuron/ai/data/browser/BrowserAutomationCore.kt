package com.neuron.ai.data.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Pure-JVM browser automation core combining patterns from nanobrowser, agent-browser,
 * and browser-use:
 * - Shadow-DOM & modal-aware Set-of-Marks DOM scanner
 * - Shared resilient target resolver (`id` -> CSS `selector` -> text/label fuzzy match)
 * - Realistic pointer/keyboard/React-input JS event dispatch + disabled state detection
 * - Granular AI-controlled scroll spec (`px`, `percent`, `pages`, `toId`/`toSelector`/`toText`, container scroll)
 * - Batch workflow step parser with `delayBeforeMs`, `delayAfterMs`, and conditional triggers
 *   (`whenUrl`, `whenText`, `whenTextGone`, `whenSelector`, `multi_click`, `fill_form`)
 */
object BrowserAutomationCore {

    val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

    data class ScrollSpec(
        val direction: String? = null,
        val pixels: Int? = null,
        val percent: Int? = null,
        val pages: Double? = null,
        val toId: Int? = null,
        val toSelector: String? = null,
        val toText: String? = null,
        val containerSelector: String? = null,
        val smooth: Boolean = false
    )

    data class ClickTargetSpec(
        val id: Int? = null,
        val selector: String? = null,
        val description: String? = null,
        val count: Int = 1,
        val delayAfterMs: Long = 0L
    )

    data class FormFieldSpec(
        val id: Int? = null,
        val selector: String? = null,
        val description: String? = null,
        val value: String,
        val clear: Boolean = true
    )

    data class BatchStepSpec(
        val action: String,
        val url: String? = null,
        val id: Int? = null,
        val selector: String? = null,
        val description: String? = null,
        val text: String? = null,
        val value: String? = null,
        val key: String? = null,
        val clear: Boolean = true,
        val submit: Boolean = false,
        val count: Int = 1,
        val script: String? = null,
        val scroll: ScrollSpec? = null,
        val clickTargets: List<ClickTargetSpec> = emptyList(),
        val formFields: List<FormFieldSpec> = emptyList(),
        val submitTarget: ClickTargetSpec? = null,
        val delayBeforeMs: Long = 0L,
        val delayAfterMs: Long = 0L,
        val whenUrl: String? = null,
        val whenText: String? = null,
        val whenTextGone: String? = null,
        val whenSelector: String? = null,
        val waitIdle: Boolean = false,
        val timeoutMs: Long = 6_000L,
        val optional: Boolean = false
    )

    fun parseBatchSteps(actionsJson: String, maxSteps: Int = 25): List<BatchStepSpec>? {
        val rawEl = runCatching { lenientJson.parseToJsonElement(actionsJson) }.getOrNull() ?: return null
        val arr = when (rawEl) {
            is JsonArray -> rawEl
            is JsonObject -> rawEl["steps"] as? JsonArray
            else -> null
        } ?: return null

        return arr.take(maxSteps).mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            parseSingleBatchStep(obj)
        }
    }

    private fun parseSingleBatchStep(obj: JsonObject): BatchStepSpec? {
        val action = str(obj, "action", "type_action", "cmd")?.lowercase()?.trim() ?: return null
        val id = intVal(obj, "id", "elementId", "ref")
        val selector = str(obj, "selector", "css")
        val description = str(obj, "description", "label", "target")
        val text = str(obj, "text", "value")
        val value = str(obj, "value", "option", "text")
        val key = str(obj, "key", "keys")
        val clear = boolVal(obj, "clear") ?: true
        val submit = boolVal(obj, "submit", "pressEnter") ?: false
        val count = (intVal(obj, "count", "clicks_count") ?: 1).coerceIn(1, 3)

        val delayBefore = (longVal(obj, "delayBeforeMs", "waitBeforeMs") ?: 0L).coerceIn(0L, 15_000L)
        val delayAfter = (longVal(obj, "delayAfterMs", "delayMs", "waitAfterMs", "delay") ?: 0L).coerceIn(0L, 15_000L)
        val waitMs = longVal(obj, "ms", "waitMs", "timeoutMs", "timeout") ?: 6_000L

        val whenUrl = str(obj, "whenUrl", "waitForUrl", "urlContains")
            ?: if (action == "wait" || action == "wait_for_url" || action == "wait_and_click" || action == "wait_and_type") {
                str(obj, "url")
            } else null
        val whenText = str(obj, "whenText", "waitForText", "untilText")
            ?: if (action == "wait" || action == "wait_and_click" || action == "wait_and_type") str(obj, "text") else null
        val whenTextGone = str(obj, "whenTextGone", "waitForTextGone", "textGone")
        val whenSelector = str(obj, "whenSelector", "waitForSelector")
            ?: if (action == "wait") str(obj, "selector") else null
        val waitIdle = boolVal(obj, "idle", "waitIdle") ?: false

        val scrollSpec = if (action == "scroll") {
            ScrollSpec(
                direction = str(obj, "direction", "dir", "to"),
                pixels = intVal(obj, "pixels", "px", "deltaY"),
                percent = intVal(obj, "percent", "pct"),
                pages = doubleVal(obj, "pages"),
                toId = intVal(obj, "toId", "id", "elementId"),
                toSelector = str(obj, "toSelector", "selector"),
                toText = str(obj, "toText", "text"),
                containerSelector = str(obj, "containerSelector", "container"),
                smooth = boolVal(obj, "smooth") ?: false
            )
        } else null

        val targetsArr = (obj["targets"] ?: obj["clicks"]) as? JsonArray
        val clickTargets = targetsArr?.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> {
                    val asInt = el.intOrNull ?: el.contentOrNull?.toIntOrNull()
                    if (asInt != null) ClickTargetSpec(id = asInt)
                    else el.contentOrNull?.takeIf { it.isNotBlank() }?.let { ClickTargetSpec(description = it) }
                }
                is JsonObject -> ClickTargetSpec(
                    id = intVal(el, "id", "elementId", "ref"),
                    selector = str(el, "selector", "css"),
                    description = str(el, "description", "text", "label"),
                    count = (intVal(el, "count") ?: 1).coerceIn(1, 3),
                    delayAfterMs = (longVal(el, "delayAfterMs", "delayMs", "ms") ?: 120L).coerceIn(0L, 10_000L)
                )
                else -> null
            }
        }.orEmpty()

        val fieldsArr = obj["fields"] as? JsonArray
        val formFields = fieldsArr?.mapNotNull { el ->
            val fObj = el as? JsonObject ?: return@mapNotNull null
            val fVal = str(fObj, "value", "text") ?: return@mapNotNull null
            FormFieldSpec(
                id = intVal(fObj, "id", "elementId", "ref"),
                selector = str(fObj, "selector", "css"),
                description = str(fObj, "description", "label", "name"),
                value = fVal,
                clear = boolVal(fObj, "clear") ?: true
            )
        }.orEmpty()

        val submitTarget = (obj["submitTarget"] ?: obj["submitButton"])?.let { el ->
            when (el) {
                is JsonPrimitive -> el.intOrNull?.let { ClickTargetSpec(id = it) }
                    ?: el.contentOrNull?.takeIf { it.isNotBlank() }?.let { ClickTargetSpec(description = it) }
                is JsonObject -> ClickTargetSpec(
                    id = intVal(el, "id", "elementId"),
                    selector = str(el, "selector"),
                    description = str(el, "description", "text")
                )
                else -> null
            }
        } ?: intVal(obj, "submitId")?.let { ClickTargetSpec(id = it) }

        return BatchStepSpec(
            action = action,
            url = str(obj, "url"),
            id = id,
            selector = selector,
            description = description,
            text = text,
            value = value,
            key = key,
            clear = clear,
            submit = submit,
            count = count,
            script = str(obj, "script", "expression"),
            scroll = scrollSpec,
            clickTargets = clickTargets,
            formFields = formFields,
            submitTarget = submitTarget,
            delayBeforeMs = delayBefore,
            delayAfterMs = delayAfter,
            whenUrl = whenUrl,
            whenText = whenText,
            whenTextGone = whenTextGone,
            whenSelector = whenSelector,
            waitIdle = waitIdle,
            timeoutMs = waitMs.coerceIn(100L, 25_000L),
            optional = boolVal(obj, "optional", "ignoreError") ?: false
        )
    }

    private fun str(obj: JsonObject, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k ->
            (obj[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
        }

    private fun intVal(obj: JsonObject, vararg keys: String): Int? =
        keys.firstNotNullOfOrNull { k ->
            val p = obj[k] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
            p.intOrNull ?: p.contentOrNull?.trim()?.removePrefix("[")?.removeSuffix("]")?.toIntOrNull()
        }

    private fun longVal(obj: JsonObject, vararg keys: String): Long? =
        keys.firstNotNullOfOrNull { k ->
            val p = obj[k] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
            p.longOrNull ?: p.contentOrNull?.trim()?.toLongOrNull()
        }

    private fun doubleVal(obj: JsonObject, vararg keys: String): Double? =
        keys.firstNotNullOfOrNull { k ->
            val p = obj[k] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
            p.doubleOrNull ?: p.contentOrNull?.trim()?.toDoubleOrNull()
        }

    private fun boolVal(obj: JsonObject, vararg keys: String): Boolean? =
        keys.firstNotNullOfOrNull { k ->
            val p = obj[k] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
            p.booleanOrNull ?: when (p.contentOrNull?.trim()?.lowercase()) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> null
            }
        }
}

/**
 * Self-contained JavaScript builders injected into Chromium WebView for fast DOM indexing,
 * shadow-DOM querying, realistic pointer/keyboard/form interactions, granular scrolling,
 * and condition polling.
 */
object BrowserDomScripts {

    fun escapeJs(value: String): String = buildString(value.length + 8) {
        for (c in value) {
            when (c) {
                '\\' -> append("\\\\")
                '\'' -> append("\\'")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\u2028' -> append("\\u2028")
                '\u2029' -> append("\\u2029")
                '<' -> append("\\x3c")
                '>' -> append("\\x3e")
                else -> append(c)
            }
        }
    }

    /**
     * Captures live page text, scroll geometry, open modal flag, and Set-of-Marks elements
     * (including open shadow roots and cursor:pointer handlers).
     */
    fun snapshotScript(maxChars: Int, indexOnly: Boolean = false): String = """
        (function(){
          try {
            var docEl = document.documentElement;
            if (!window.__neuronErrorTrap) {
              window.__neuronErrorTrap = true;
              window.__neuronCapturedErrors = [];
              window.addEventListener('error', function(ev){
                try {
                  var msg = ev && ev.message ? ev.message : 'Uncaught script error';
                  var loc = ev && ev.filename ? (' at ' + ev.filename + ':' + (ev.lineno || 0)) : '';
                  if (window.__neuronCapturedErrors.length < 25) window.__neuronCapturedErrors.push('[JS_ERROR] ' + msg + loc);
                } catch (_) {}
              });
              window.addEventListener('unhandledrejection', function(ev){
                try {
                  var r = ev && ev.reason ? (ev.reason.message || String(ev.reason)) : 'Unhandled promise rejection';
                  if (window.__neuronCapturedErrors.length < 25) window.__neuronCapturedErrors.push('[PROMISE_REJECTION] ' + r);
                } catch (_) {}
              });
            }
            var scrollY = Math.round(window.scrollY || docEl.scrollTop || 0);
            var viewW = Math.max(1, window.innerWidth || docEl.clientWidth || 1080);
            var horizontalOverflowPx = Math.max(0, Math.round((docEl.scrollWidth || 0) - viewW));
            var viewH = Math.max(1, window.innerHeight || docEl.clientHeight || 800);
            var contentH = Math.max(viewH, docEl.scrollHeight || (document.body ? document.body.scrollHeight : viewH));
            var maxScroll = Math.max(0, contentH - viewH);
            var scrollPct = maxScroll > 0 ? Math.min(100, Math.max(0, Math.round((scrollY / maxScroll) * 100))) : 0;

            var modalRoots = [].slice.call(document.querySelectorAll('dialog[open],[aria-modal="true"],[role="dialog"],[role="alertdialog"]'))
              .filter(function(m){
                var r = m.getBoundingClientRect();
                var s = window.getComputedStyle(m);
                return r.width > 20 && r.height > 20 && s.display !== 'none' && s.visibility !== 'hidden';
              });
            var modalOpen = modalRoots.length > 0;

            function collectRoots(root, out) {
              out.push(root);
              var all = root.querySelectorAll ? root.querySelectorAll('*') : [];
              for (var i = 0; i < all.length && out.length < 24; i++) {
                if (all[i].shadowRoot) collectRoots(all[i].shadowRoot, out);
              }
            }
            var roots = [];
            collectRoots(document, roots);

            function cssHint(el) {
              if (el.id && /^[A-Za-z_][A-Za-z0-9_-]*$/.test(el.id)) return '#' + el.id;
              var tid = el.getAttribute('data-testid') || el.getAttribute('data-test');
              if (tid) return '[data-testid="' + tid.replace(/"/g, '\\"') + '"]';
              var name = el.getAttribute('name');
              if (name) return el.tagName.toLowerCase() + '[name="' + name.replace(/"/g, '\\"') + '"]';
              return '';
            }

            window.__neuronElements = {};
            var seenNodes = typeof Set === 'function' ? new Set() : null;
            var candidateNodes = [];
            var selectorQuery = 'a[href],button,input:not([type=hidden]),select,textarea,summary,[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[role=checkbox],[role=radio],[role=switch],[role=combobox],[contenteditable=true],[onclick]';

            if (modalOpen) {
              for (var mi = modalRoots.length - 1; mi >= 0; mi--) {
                var mList = modalRoots[mi].querySelectorAll(selectorQuery);
                for (var k = 0; k < mList.length; k++) candidateNodes.push(mList[k]);
              }
            }
            for (var rIdx = 0; rIdx < roots.length; rIdx++) {
              var qList = roots[rIdx].querySelectorAll(selectorQuery);
              for (var q = 0; q < qList.length; q++) candidateNodes.push(qList[q]);
            }
            if (candidateNodes.length < 20) {
              var divBtns = document.querySelectorAll('div[tabindex],span[tabindex],li[tabindex],div[role],span[role]');
              for (var di = 0; di < divBtns.length && di < 80; di++) candidateNodes.push(divBtns[di]);
            }

            var elements = [];
            var links = [];
            var images = [];
            var idx = 1;
            var maxEl = ${if (indexOnly) 85 else 75};
            for (var i = 0; i < candidateNodes.length && elements.length < maxEl; i++) {
              var el = candidateNodes[i];
              if (seenNodes) {
                if (seenNodes.has(el)) continue;
                seenNodes.add(el);
              }
              var rect = el.getBoundingClientRect();
              if (rect.width < 2 || rect.height < 2) continue;
              var style = window.getComputedStyle(el);
              if (style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') === 0) continue;
              var inViewport = rect.bottom >= -180 && rect.top <= (viewH + 360);
              if (!inViewport && elements.length > 20) continue;

              var tag = el.tagName.toLowerCase();
              var role = el.getAttribute('role') || (tag === 'input' ? (el.type || 'input') : tag);
              var label = (el.innerText || el.textContent || el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('name') || el.getAttribute('title') || el.value || '').replace(/\s+/g, ' ').trim();
              if (!label && tag !== 'input' && tag !== 'select' && tag !== 'textarea') continue;

              var disabled = Boolean(el.disabled) || el.getAttribute('aria-disabled') === 'true';
              var checked = (typeof el.checked === 'boolean' && (el.type === 'checkbox' || el.type === 'radio'))
                ? el.checked
                : (el.getAttribute('aria-checked') === 'true' ? true : (el.getAttribute('aria-checked') === 'false' ? false : null));
              var href = (tag === 'a' && el.href) ? el.href : null;
              if (!${indexOnly} && href && href.indexOf('http') === 0 && links.length < 60) links.push(href);

              window.__neuronElements[idx] = el;
              elements.push({
                id: idx,
                tag: tag,
                role: role,
                label: label.slice(0, 96),
                value: (typeof el.value === 'string' && el.type !== 'password' ? el.value.slice(0, 60) : (el.type === 'password' && el.value ? '***' : '')),
                href: href,
                selector: cssHint(el) || null,
                disabled: disabled,
                checked: checked
              });
              idx++;
            }

            var text = '';
            if (!${indexOnly}) {
              text = (document.body && document.body.innerText) ? document.body.innerText.trim().slice(0, $maxChars) : '';
              var seenImages = {};
              function collectImage(rawUrl, alt, source, w, h) {
                if (!rawUrl || typeof rawUrl !== 'string' || images.length >= 24) return;
                var u = rawUrl.trim();
                if (!u || u.indexOf('data:') === 0 || u.indexOf('blob:') === 0 || u.indexOf('javascript:') === 0) return;
                try { u = new URL(u, window.location.href).href; } catch (e) { return; }
                if (u.indexOf('http') !== 0) return;
                var key = u.split('#')[0].toLowerCase();
                if (seenImages[key]) return;
                seenImages[key] = true;
                images.push({ url: u, alt: alt ? String(alt).slice(0, 300) : '', source: source || 'img', width: w || 0, height: h || 0 });
              }
              var metas = document.querySelectorAll('meta[property="og:image"],meta[property="og:image:url"],meta[name="twitter:image"]');
              for (var mi = 0; mi < metas.length; mi++) collectImage(metas[mi].getAttribute('content'), '', metas[mi].getAttribute('property') || 'meta', 0, 0);
              var imgs = document.querySelectorAll('img');
              for (var ii = 0; ii < imgs.length && images.length < 24; ii++) {
                var im = imgs[ii];
                collectImage(im.getAttribute('data-src') || im.getAttribute('data-original') || im.currentSrc || im.src || '', im.getAttribute('alt') || im.getAttribute('title') || '', 'img', im.naturalWidth || 0, im.naturalHeight || 0);
              }
            }

            return JSON.stringify({
              url: window.location.href || '',
              title: document.title || '',
              text: text,
              scrollPct: scrollPct,
              scrollY: scrollY,
              maxScrollY: maxScroll,
              viewportHeight: viewH,
              contentHeight: contentH,
              modalOpen: modalOpen,
              horizontalOverflowPx: horizontalOverflowPx,
              jsErrors: (window.__neuronCapturedErrors || []).slice(0, 25),
              links: links,
              elements: elements,
              images: images
            });
          } catch (e) {
            return JSON.stringify({ url: window.location.href || '', title: document.title || '', text: '', scrollPct: 0, scrollY: 0, maxScrollY: 0, viewportHeight: 0, contentHeight: 0, modalOpen: false, horizontalOverflowPx: 0, jsErrors: [], links: [], elements: [], images: [] });
          }
        })()
    """.trimIndent()

    private fun resolverJs(id: Int?, selector: String?, description: String?, fallbackSelectors: String): String {
        val escSel = selector?.takeIf { it.isNotBlank() }?.let(::escapeJs)
        val escDesc = description?.takeIf { it.isNotBlank() }?.let(::escapeJs)
        return """
            function queryDeep(sel) {
              if (!sel) return null;
              try {
                var direct = document.querySelector(sel);
                if (direct) return direct;
              } catch (e) {}
              var all = document.querySelectorAll('*');
              for (var i = 0; i < all.length; i++) {
                if (all[i].shadowRoot) {
                  try {
                    var inner = all[i].shadowRoot.querySelector(sel);
                    if (inner) return inner;
                  } catch (e2) {}
                }
              }
              return null;
            }
            function resolveTarget() {
              ${if (id != null) """
              var byId = window.__neuronElements && window.__neuronElements[$id];
              if (byId && byId.isConnected) return byId;
              """ else ""}
              ${if (escSel != null) """
              var bySel = queryDeep('$escSel');
              if (bySel) return bySel;
              """ else ""}
              ${if (escDesc != null) """
              var needle = '$escDesc'.toLowerCase();
              var scope = [].slice.call(document.querySelectorAll('$fallbackSelectors'));
              var exact = scope.find(function(e) {
                var lbl = ((e.innerText || e.getAttribute('aria-label') || e.placeholder || e.name || e.title || e.value || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
                return lbl === needle;
              });
              if (exact) return exact;
              var partial = scope.find(function(e) {
                var r = e.getBoundingClientRect();
                if (r.width < 1 || r.height < 1) return false;
                var lbl = ((e.innerText || e.getAttribute('aria-label') || e.placeholder || e.name || e.title || e.value || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
                return lbl.indexOf(needle) !== -1;
              });
              if (partial) return partial;
              """ else ""}
              return null;
            }
        """.trimIndent()
    }

    fun clickScript(id: Int? = null, selector: String? = null, description: String? = null, count: Int = 1): String = """
        (function(){
          try {
            ${resolverJs(id, selector, description, "a,button,[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[type=submit],[type=button],[type=checkbox],[type=radio],[onclick]")}
            var el = resolveTarget();
            if (!el) return 'NOT_FOUND';
            if (el.disabled || el.getAttribute('aria-disabled') === 'true') {
              return 'DISABLED:' + ((el.innerText || el.getAttribute('aria-label') || el.tagName) + '').slice(0, 50);
            }
            el.scrollIntoView({block:'center', behavior:'instant'});
            var rect = el.getBoundingClientRect();
            var cx = rect.left + rect.width / 2;
            var cy = rect.top + rect.height / 2;
            el.style.outline = '3px solid #4F46E5';
            var clicks = ${count.coerceIn(1, 3)};
            for (var c = 0; c < clicks; c++) {
              ['pointerdown','mousedown'].forEach(function(ev){
                el.dispatchEvent(new MouseEvent(ev, {bubbles:true, cancelable:true, view:window, clientX:cx, clientY:cy, button:0}));
              });
              if (typeof el.focus === 'function') el.focus();
              ['pointerup','mouseup'].forEach(function(ev){
                el.dispatchEvent(new MouseEvent(ev, {bubbles:true, cancelable:true, view:window, clientX:cx, clientY:cy, button:0}));
              });
              el.click();
            }
            return 'CLICKED:' + ((el.innerText || el.getAttribute('aria-label') || el.tagName) + '').replace(/\s+/g, ' ').trim().slice(0, 60);
          } catch (e) {
            return 'ERR:' + e.message;
          }
        })()
    """.trimIndent()

    fun typeScript(
        id: Int? = null,
        selector: String? = null,
        description: String? = null,
        text: String,
        clear: Boolean = true,
        submit: Boolean = false
    ): String {
        val escText = escapeJs(text)
        val submitJs = if (submit) {
            """
            el.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true, cancelable:true}));
            el.dispatchEvent(new KeyboardEvent('keypress', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true, cancelable:true}));
            el.dispatchEvent(new KeyboardEvent('keyup', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true}));
            if (el.form) {
              if (typeof el.form.requestSubmit === 'function') el.form.requestSubmit(); else el.form.submit();
            }
            """.trimIndent()
        } else ""
        return """
            (function(){
              try {
                ${resolverJs(id, selector, description, "input:not([type=hidden]),textarea,select,[contenteditable=true],[role=textbox],[role=searchbox]")}
                var el = resolveTarget();
                if (!el) return 'NOT_FOUND';
                if (el.disabled || el.readOnly) return 'DISABLED:' + (el.name || el.tagName);
                el.scrollIntoView({block:'center', behavior:'instant'});
                el.focus();
                el.style.outline = '3px solid #10B981';
                var nextVal = ${if (clear) "'$escText'" else "(el.value || el.textContent || '') + '$escText'"};
                if (el.isContentEditable) {
                  el.textContent = nextVal;
                  el.dispatchEvent(new Event('input', {bubbles:true}));
                  el.dispatchEvent(new Event('change', {bubbles:true}));
                } else {
                  var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                  var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                  if (desc && desc.set) desc.set.call(el, nextVal); else el.value = nextVal;
                  el.dispatchEvent(new Event('input', {bubbles:true}));
                  el.dispatchEvent(new Event('change', {bubbles:true}));
                }
                $submitJs
                return 'TYPED';
              } catch (e) {
                return 'ERR:' + e.message;
              }
            })()
        """.trimIndent()
    }

    fun selectScript(
        id: Int? = null,
        selector: String? = null,
        description: String? = null,
        value: String
    ): String {
        val escVal = escapeJs(value)
        return """
            (function(){
              try {
                ${resolverJs(id, selector, description, "select,[role=combobox],[role=listbox]")}
                var el = resolveTarget();
                if (!el) return 'NOT_FOUND';
                var target = '$escVal'.toLowerCase();
                if (el.tagName === 'SELECT') {
                  var opt = [].slice.call(el.options).find(function(o){
                    return (o.value || '').toLowerCase() === target || (o.text || '').trim().toLowerCase() === target || (o.text || '').toLowerCase().indexOf(target) !== -1;
                  });
                  if (!opt) return 'NO_OPTION';
                  el.value = opt.value;
                  el.dispatchEvent(new Event('input', {bubbles:true}));
                  el.dispatchEvent(new Event('change', {bubbles:true}));
                  return 'SELECTED';
                }
                el.click();
                var opts = [].slice.call(document.querySelectorAll('[role=option],[role=menuitem]'));
                var match = opts.find(function(o){ return (o.innerText || '').toLowerCase().indexOf(target) !== -1; });
                if (!match) return 'NO_OPTION';
                match.click();
                return 'SELECTED';
              } catch (e) {
                return 'ERR:' + e.message;
              }
            })()
        """.trimIndent()
    }

    fun hoverScript(id: Int? = null, selector: String? = null, description: String? = null): String = """
        (function(){
          try {
            ${resolverJs(id, selector, description, "a,button,[role=button],[role=menuitem],input,select")}
            var el = resolveTarget();
            if (!el) return 'NOT_FOUND';
            el.scrollIntoView({block:'center', behavior:'instant'});
            ['pointerover','pointerenter','mouseover','mouseenter','mousemove'].forEach(function(ev){
              el.dispatchEvent(new MouseEvent(ev, {bubbles:true, cancelable:true, view:window}));
            });
            return 'HOVERED';
          } catch (e) { return 'ERR:' + e.message; }
        })()
    """.trimIndent()

    fun pressKeyScript(key: String, id: Int? = null, selector: String? = null, description: String? = null): String {
        val escKey = escapeJs(key)
        return """
            (function(){
              try {
                var el = null;
                ${if (id != null || !selector.isNullOrBlank() || !description.isNullOrBlank()) """
                ${resolverJs(id, selector, description, "input,textarea,button,a,[contenteditable=true]")}
                el = resolveTarget();
                if (el && typeof el.focus === 'function') el.focus();
                """ else ""}
                el = el || document.activeElement || document.body;
                var init = { key: '$escKey', code: '$escKey', bubbles: true, cancelable: true };
                el.dispatchEvent(new KeyboardEvent('keydown', init));
                el.dispatchEvent(new KeyboardEvent('keypress', init));
                el.dispatchEvent(new KeyboardEvent('keyup', init));
                if ('$escKey' === 'Enter' && el && el.form) {
                  if (typeof el.form.requestSubmit === 'function') el.form.requestSubmit(); else el.form.submit();
                }
                return 'PRESSED';
              } catch (e) { return 'ERR:' + e.message; }
            })()
        """.trimIndent()
    }

    /**
     * Granular scroll engine supporting exact pixels, percent of page, viewport pages,
     * direction, scrolling to an element/text, or scrolling a specific container element.
     */
    fun scrollScript(spec: BrowserAutomationCore.ScrollSpec): String {
        val dir = spec.direction?.lowercase()?.trim().orEmpty()
        val escToSel = spec.toSelector?.takeIf { it.isNotBlank() }?.let(::escapeJs)
        val escToText = spec.toText?.takeIf { it.isNotBlank() }?.let(::escapeJs)
        val escContainer = spec.containerSelector?.takeIf { it.isNotBlank() }?.let(::escapeJs)
        val behavior = if (spec.smooth) "smooth" else "instant"

        return """
            (function(){
              try {
                ${if (spec.toId != null || escToSel != null || escToText != null) """
                var target = null;
                ${if (spec.toId != null) "target = (window.__neuronElements && window.__neuronElements[${spec.toId}]) || null;" else ""}
                ${if (escToSel != null) "if (!target) target = document.querySelector('$escToSel');" else ""}
                ${if (escToText != null) """
                if (!target) {
                  var q = '$escToText'.toLowerCase();
                  var nodes = document.querySelectorAll('h1,h2,h3,h4,p,li,a,button,div,span,section');
                  for (var ni = 0; ni < nodes.length; ni++) {
                    var txt = (nodes[ni].innerText || '').toLowerCase();
                    if (txt && txt.indexOf(q) !== -1 && nodes[ni].getBoundingClientRect().height > 0) {
                      target = nodes[ni];
                      if (nodes[ni].children.length <= 2) break;
                    }
                  }
                }
                """ else ""}
                if (!target) return JSON.stringify({error:'Target element/text to scroll to was not found'});
                target.scrollIntoView({block:'center', behavior:'$behavior'});
                var docEl = document.documentElement;
                var sy = Math.round(window.scrollY || docEl.scrollTop || 0);
                var vh = Math.max(1, window.innerHeight || docEl.clientHeight || 800);
                var ch = Math.max(vh, docEl.scrollHeight || vh);
                var maxY = Math.max(0, ch - vh);
                return JSON.stringify({scrolledPx:0, scrollY:sy, maxScrollY:maxY, viewportHeight:vh, contentHeight:ch, scrollPct:maxY>0?Math.round((sy/maxY)*100):0, atTop:sy<=1, atBottom:sy>=maxY-2});
                """ else ""}

                var scroller = ${if (escContainer != null) "document.querySelector('$escContainer')" else "null"};
                var isDoc = !scroller;
                var el = scroller || document.scrollingElement || document.documentElement;
                var vh = isDoc ? Math.max(1, window.innerHeight || el.clientHeight || 800) : Math.max(1, el.clientHeight);
                var ch = Math.max(vh, el.scrollHeight || vh);
                var maxY = Math.max(0, ch - vh);
                var maxX = Math.max(0, (el.scrollWidth || 0) - (isDoc ? (window.innerWidth || el.clientWidth) : el.clientWidth));
                var beforeY = isDoc ? (window.scrollY || el.scrollTop || 0) : el.scrollTop;
                var beforeX = isDoc ? (window.scrollX || el.scrollLeft || 0) : el.scrollLeft;
                var targetY = beforeY;
                var targetX = beforeX;

                var hasPx = ${spec.pixels != null};
                var pxVal = ${spec.pixels ?: 0};
                var hasPct = ${spec.percent != null};
                var pctVal = ${spec.percent ?: 0};
                var hasPages = ${spec.pages != null};
                var pagesVal = ${spec.pages ?: 0.0};
                var sign = ('$dir' === 'up' || '$dir' === 'left') ? -1 : 1;

                if ('$dir' === 'top') {
                  targetY = 0;
                } else if ('$dir' === 'bottom') {
                  targetY = maxY;
                } else if (hasPct) {
                  targetY = Math.round((Math.min(100, Math.max(0, pctVal)) / 100) * maxY);
                } else if (hasPx) {
                  if ('$dir' === 'left' || '$dir' === 'right') targetX = beforeX + sign * Math.abs(pxVal);
                  else targetY = ('$dir' === 'up' || '$dir' === 'down') ? beforeY + sign * Math.abs(pxVal) : beforeY + pxVal;
                } else if (hasPages) {
                  targetY = beforeY + sign * Math.round(pagesVal * vh * 0.92);
                } else if ('$dir' === 'left') {
                  targetX = beforeX - Math.round((isDoc ? window.innerWidth : el.clientWidth) * 0.75);
                } else if ('$dir' === 'right') {
                  targetX = beforeX + Math.round((isDoc ? window.innerWidth : el.clientWidth) * 0.75);
                } else {
                  targetY = beforeY + sign * Math.round(vh * 0.8);
                }

                targetY = Math.min(maxY, Math.max(0, Math.round(targetY)));
                targetX = Math.min(maxX, Math.max(0, Math.round(targetX)));
                if (isDoc) {
                  window.scrollTo({top: targetY, left: targetX, behavior: '$behavior'});
                } else {
                  el.scrollTo({top: targetY, left: targetX, behavior: '$behavior'});
                }
                var afterY = isDoc ? Math.round(window.scrollY || el.scrollTop || targetY) : Math.round(el.scrollTop || targetY);
                var moved = Math.round(afterY - beforeY);
                return JSON.stringify({
                  scrolledPx: moved,
                  scrollY: afterY,
                  maxScrollY: maxY,
                  viewportHeight: vh,
                  contentHeight: ch,
                  scrollPct: maxY > 0 ? Math.min(100, Math.max(0, Math.round((afterY / maxY) * 100))) : 0,
                  atTop: afterY <= 1,
                  atBottom: afterY >= maxY - 2
                });
              } catch (e) {
                return JSON.stringify({error: e.message});
              }
            })()
        """.trimIndent()
    }

    /** Adapted from vercel-labs/agent-browser scroll-settle.js for fast post-scroll settle checks. */
    fun scrollSettleProbeJs(): String = """
        (function(){
          try {
            var el = document.scrollingElement || document.documentElement;
            var y = Math.round(window.scrollY || (el ? el.scrollTop : 0) || 0);
            var x = Math.round(window.scrollX || (el ? el.scrollLeft : 0) || 0);
            return x + ',' + y + ':' + (document.body ? document.body.innerText.length : 0);
          } catch (e) { return '0,0:0'; }
        })()
    """.trimIndent()

    fun checkConditionScript(
        urlContains: String? = null,
        text: String? = null,
        textGone: String? = null,
        selector: String? = null
    ): String {
        val escUrl = urlContains?.takeIf { it.isNotBlank() }?.let { escapeJs(it.lowercase()) }
        val escText = text?.takeIf { it.isNotBlank() }?.let { escapeJs(it.lowercase()) }
        val escGone = textGone?.takeIf { it.isNotBlank() }?.let { escapeJs(it.lowercase()) }
        val escSel = selector?.takeIf { it.isNotBlank() }?.let(::escapeJs)
        return """
            (function(){
              try {
                var href = (window.location.href || '').toLowerCase();
                var body = (document.body && document.body.innerText) ? document.body.innerText.toLowerCase() : '';
                ${if (escUrl != null) "if (href.indexOf('$escUrl') === -1) return 'WAIT:url=' + window.location.href;" else ""}
                ${if (escText != null) "if (body.indexOf('$escText') === -1) return 'WAIT:missing_text';" else ""}
                ${if (escGone != null) "if (body.indexOf('$escGone') !== -1) return 'WAIT:text_still_present';" else ""}
                ${if (escSel != null) """
                var selNode = document.querySelector('$escSel');
                if (!selNode) {
                  var hosts = document.querySelectorAll('*');
                  for (var hi = 0; hi < hosts.length && !selNode; hi++) {
                    if (hosts[hi].shadowRoot) {
                      try { selNode = hosts[hi].shadowRoot.querySelector('$escSel'); } catch (e2) {}
                    }
                  }
                }
                if (!selNode) return 'WAIT:missing_selector';
                var sr = selNode.getBoundingClientRect();
                var ss = window.getComputedStyle(selNode);
                if (sr.width < 1 || sr.height < 1 || ss.display === 'none' || ss.visibility === 'hidden') return 'WAIT:selector_hidden';
                """ else ""}
                return 'READY';
              } catch (e) { return 'WAIT:err'; }
            })()
        """.trimIndent()
    }
}
