// Translates visible Backloggd page text in place via the native BackloggdTranslate bridge,
// keeping the WebView on backloggd.com with working login cookies, themes, and Turbo Drive.
(function () {
    if (window.__backloggdTranslate) {
        return;
    }

    var SKIP_SELECTOR = 'script, style, noscript, textarea, input, select, option, code, pre, svg, '
            + '[contenteditable=""], [contenteditable="true"], [translate="no"], .notranslate, '
            + '.navbar, footer.footer';
    var LETTER_RE = /[A-Za-z\u00C0-\u024F\u0370-\u03FF\u0400-\u04FF\u0590-\u05FF\u0600-\u06FF\u0900-\u097F\u0E00-\u0E7F\u3040-\u30FF\u3400-\u4DBF\u4E00-\u9FFF\uAC00-\uD7AF]/;
    var URL_RE = /^https?:\/\/\S+$/i;
    var HANDLE_RE = /^@[A-Za-z0-9_.-]+$/;
    var MAX_BATCH_TEXTS = 25;
    var MAX_BATCH_CHARS = 2000;

    var active = false;
    var bridgeToken = null;
    var nextRequestId = 0;
    var scanTimer = null;
    var inFlight = new WeakSet();
    var originals = new WeakMap();
    var translatedValues = new WeakMap();
    var translatedNodes = new Set();
    var pendingBatches = new Map();

    var observer = new MutationObserver(function () {
        if (active) {
            scheduleScan();
        }
    });

    function scheduleScan() {
        if (scanTimer !== null) {
            clearTimeout(scanTimer);
        }
        scanTimer = setTimeout(function () {
            scanTimer = null;
            if (active) {
                scan();
            }
        }, 250);
    }

    function isEligibleTextNode(node) {
        if (!node || !node.parentElement) {
            return false;
        }
        if (inFlight.has(node) || originals.has(node)) {
            return false;
        }
        var raw = node.nodeValue;
        if (!raw) {
            return false;
        }
        if (translatedValues.get(node) === raw) {
            return false;
        }
        if (node.parentElement.closest(SKIP_SELECTOR)) {
            return false;
        }
        var match = raw.match(/^(\s*)([\s\S]*?)(\s*)$/);
        if (!match) {
            return false;
        }
        var trimmed = match[2];
        if (trimmed.length < 2 || !LETTER_RE.test(trimmed)) {
            return false;
        }
        if (URL_RE.test(trimmed) || HANDLE_RE.test(trimmed)) {
            return false;
        }
        return true;
    }

    function scan() {
        if (!active || !document.body || !window.BackloggdTranslate) {
            return;
        }
        var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null);
        var entries = [];
        var node;
        while ((node = walker.nextNode()) !== null) {
            if (!isEligibleTextNode(node)) {
                continue;
            }
            var match = node.nodeValue.match(/^(\s*)([\s\S]*?)(\s*)$/);
            entries.push({
                node: node,
                leading: match[1],
                trimmed: match[2],
                trailing: match[3]
            });
        }
        if (entries.length === 0) {
            return;
        }

        var batchEntries = [];
        var uniqueTexts = [];
        var textToIndex = Object.create(null);
        var batchChars = 0;

        function flushBatch() {
            if (uniqueTexts.length === 0) {
                return;
            }
            var requestId = ++nextRequestId;
            pendingBatches.set(requestId, batchEntries);
            window.BackloggdTranslate.translateBatch(bridgeToken, requestId, JSON.stringify(uniqueTexts));
            batchEntries = [];
            uniqueTexts = [];
            textToIndex = Object.create(null);
            batchChars = 0;
        }

        for (var i = 0; i < entries.length; i++) {
            var entry = entries[i];
            var idx = textToIndex[entry.trimmed];
            if (idx === undefined) {
                if (uniqueTexts.length >= MAX_BATCH_TEXTS
                        || (uniqueTexts.length > 0 && batchChars + entry.trimmed.length > MAX_BATCH_CHARS)) {
                    flushBatch();
                }
                idx = uniqueTexts.length;
                textToIndex[entry.trimmed] = idx;
                uniqueTexts.push(entry.trimmed);
                batchChars += entry.trimmed.length;
            }
            inFlight.add(entry.node);
            entry.textIndex = idx;
            batchEntries.push(entry);
        }
        flushBatch();
    }

    function start(token) {
        bridgeToken = token;
        active = true;
        observer.disconnect();
        if (document.body) {
            observer.observe(document.body, {childList: true, subtree: true});
        }
        scan();
    }

    function apply(requestId, translationsJson) {
        var batchEntries = pendingBatches.get(requestId);
        pendingBatches.delete(requestId);
        if (!batchEntries) {
            return;
        }
        for (var i = 0; i < batchEntries.length; i++) {
            inFlight.delete(batchEntries[i].node);
        }
        if (!active) {
            return;
        }
        var translations;
        try {
            translations = JSON.parse(translationsJson);
        } catch (e) {
            return;
        }
        if (!Array.isArray(translations)) {
            return;
        }
        for (var j = 0; j < batchEntries.length; j++) {
            var entry = batchEntries[j];
            var node = entry.node;
            if (!node.isConnected) {
                continue;
            }
            var translated = translations[entry.textIndex];
            if (typeof translated !== 'string' || !translated || translated === entry.trimmed) {
                continue;
            }
            if (!originals.has(node)) {
                originals.set(node, node.nodeValue);
            }
            var nextValue = entry.leading + translated + entry.trailing;
            translatedValues.set(node, nextValue);
            translatedNodes.add(node);
            node.nodeValue = nextValue;
        }
    }

    function restore() {
        active = false;
        if (scanTimer !== null) {
            clearTimeout(scanTimer);
            scanTimer = null;
        }
        observer.disconnect();
        pendingBatches.clear();
        inFlight = new WeakSet();
        translatedNodes.forEach(function (node) {
            if (node.isConnected && originals.has(node)) {
                node.nodeValue = originals.get(node);
            }
        });
        translatedNodes.clear();
        originals = new WeakMap();
        translatedValues = new WeakMap();
    }

    window.__backloggdTranslate = {
        start: start,
        apply: apply,
        restore: restore
    };
})();
