// In-page translation for Backloggd: supports both automatic full-page translation and an
// on-demand "Translate" / "Show original" option inside each review/comment's context menu.
(function () {
    if (window.__backloggdTranslate) {
        return;
    }

    var SKIP_SELECTOR = 'script, style, noscript, textarea, input, select, option, code, pre, svg, '
            + 'button, time, .dropdown-menu, .username-link, [data-backloggd-translate-ui], '
            + '[contenteditable=""], [contenteditable="true"], [translate="no"], .notranslate, '
            + '.navbar, footer.footer';
    var CONTAINER_SELECTOR = '.review-card, article.review:not(.review--loading), #review-container, '
            + '.review-detail, .review-page, .comment, .comment-card, .journal_entry, '
            + '.list-description, #list-description, .user-bio, #user-bio';
    var BODY_SELECTOR = '.review-body, .review__body, .comment-body, .journal-entry-body, '
            + '.list-description, .user-bio, .card-text';
    var LETTER_RE = /[A-Za-z\u00C0-\u024F\u0370-\u03FF\u0400-\u04FF\u0590-\u05FF\u0600-\u06FF\u0900-\u097F\u0E00-\u0E7F\u3040-\u30FF\u3400-\u4DBF\u4E00-\u9FFF\uAC00-\uD7AF]/;
    var URL_RE = /^https?:\/\/\S+$/i;
    var HANDLE_RE = /^@[A-Za-z0-9_.-]+$/;
    var MAX_BATCH_TEXTS = 25;
    var MAX_BATCH_CHARS = 2000;

    var autoEnabled = false;
    var bridgeToken = null;
    var labels = {
        translate: 'Translate',
        showOriginal: 'Show original',
        translating: 'Translating\u2026'
    };

    var nextRequestId = 0;
    var domTimer = null;
    var inFlight = new WeakSet();
    var originals = new WeakMap();
    var translatedValues = new WeakMap();
    var translatedNodes = new Set();
    var pendingBatches = new Map();

    var menuItemByContainer = new WeakMap();
    var containerBodyMap = new WeakMap();
    var attachedContainers = new Set();
    var manuallyRestored = new WeakSet();
    var containerPendingCounts = new WeakMap();
    var containerHadChanges = new WeakMap();

    var observer = new MutationObserver(function () {
        scheduleDomSync();
    });

    document.addEventListener('click', function (e) {
        var target = e.target;
        if (!target || !target.closest) {
            closeAllCustomMenus();
            return;
        }
        if (!target.closest('.app-translate-menu-wrap')) {
            closeAllCustomMenus();
        }
    });

    function closeAllCustomMenus(exceptMenu) {
        var openMenus = document.querySelectorAll('.app-translate-menu.open');
        for (var i = 0; i < openMenus.length; i++) {
            if (openMenus[i] !== exceptMenu) {
                openMenus[i].classList.remove('open');
                var wrap = openMenus[i].closest('.app-translate-menu-wrap');
                var btn = wrap ? wrap.querySelector('.app-translate-menu-btn') : null;
                if (btn) {
                    btn.setAttribute('aria-expanded', 'false');
                }
            }
        }
    }

    function closeAncestorDropdown(el) {
        var menu = el.closest('.dropdown-menu');
        if (menu) {
            menu.classList.remove('show');
            var parent = menu.closest('.dropdown, .dropup, .btn-group');
            if (parent) {
                parent.classList.remove('show');
                var toggle = parent.querySelector('[data-toggle="dropdown"]');
                if (toggle) {
                    toggle.setAttribute('aria-expanded', 'false');
                }
            }
        }
        var customMenu = el.closest('.app-translate-menu');
        if (customMenu) {
            customMenu.classList.remove('open');
            var wrap = customMenu.closest('.app-translate-menu-wrap');
            var btn = wrap ? wrap.querySelector('.app-translate-menu-btn') : null;
            if (btn) {
                btn.setAttribute('aria-expanded', 'false');
            }
        }
    }

    function scheduleDomSync() {
        if (domTimer !== null) {
            clearTimeout(domTimer);
        }
        domTimer = setTimeout(function () {
            domTimer = null;
            attachMenus();
            if (autoEnabled) {
                scanRoot(document.body, false, null);
            }
        }, 250);
    }

    function isEligibleTextNode(node, respectManualRestore) {
        if (!node || !node.parentElement) {
            return false;
        }
        if (inFlight.has(node) || originals.has(node)) {
            return false;
        }
        var raw = node.nodeValue;
        if (!raw || translatedValues.get(node) === raw) {
            return false;
        }
        if (node.parentElement.closest(SKIP_SELECTOR)) {
            return false;
        }
        if (respectManualRestore) {
            var owner = node.parentElement.closest(CONTAINER_SELECTOR);
            if (owner && manuallyRestored.has(owner)) {
                return false;
            }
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

    function resolveBodyForContainer(container) {
        var candidates = container.querySelectorAll(BODY_SELECTOR);
        for (var i = 0; i < candidates.length; i++) {
            var candidate = candidates[i];
            if (candidate.closest(CONTAINER_SELECTOR) === container) {
                return candidate;
            }
        }
        return container;
    }

    function hasAnyEligibleOrTranslatedText(root) {
        var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
        var node;
        while ((node = walker.nextNode()) !== null) {
            if (originals.has(node) || isEligibleTextNode(node, false)) {
                return true;
            }
        }
        return false;
    }

    function isRootTranslated(root) {
        var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
        var node;
        while ((node = walker.nextNode()) !== null) {
            if (originals.has(node)) {
                return true;
            }
        }
        return false;
    }

    function findItemDropdownMenu(container) {
        var menus = container.querySelectorAll('.dropdown-menu');
        for (var i = 0; i < menus.length; i++) {
            var menu = menus[i];
            if (menu.classList.contains('dropdown-sort')
                    || menu.closest('#nav-interactables, .navbar, [data-backloggd-translate-ui]')) {
                continue;
            }
            if (menu.closest(CONTAINER_SELECTOR) === container) {
                return menu;
            }
        }
        return null;
    }

    function createTranslateMenuItem(container, existingMenu) {
        var isNavList = existingMenu && existingMenu.querySelector('li.nav-item, a.nav-link')
                && !existingMenu.querySelector('.dropdown-item');
        var item = document.createElement(existingMenu ? 'a' : 'button');
        if (existingMenu) {
            item.href = '#';
            item.className = isNavList ? 'nav-link' : 'dropdown-item';
        } else {
            item.type = 'button';
            item.className = 'app-translate-menu-item';
        }
        item.setAttribute('data-backloggd-translate-item', '1');
        item.setAttribute('role', 'menuitem');
        item.textContent = labels.translate;
        item.addEventListener('click', function (e) {
            e.preventDefault();
            e.stopPropagation();
            closeAncestorDropdown(item);
            toggleContainer(container);
        });

        if (isNavList) {
            var li = document.createElement('li');
            li.className = 'nav-item';
            li.setAttribute('data-backloggd-translate-ui', '1');
            li.appendChild(item);
            return { wrapper: li, control: item };
        }
        return { wrapper: item, control: item };
    }

    function injectCustomMenuButton(container) {
        var wrap = document.createElement('div');
        wrap.className = 'app-translate-menu-wrap';
        wrap.setAttribute('data-backloggd-translate-ui', '1');

        var btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'app-translate-menu-btn';
        btn.setAttribute('aria-haspopup', 'true');
        btn.setAttribute('aria-expanded', 'false');
        btn.setAttribute('aria-label', labels.translate);
        btn.innerHTML = '&#8943;';

        var menu = document.createElement('div');
        menu.className = 'app-translate-menu';
        menu.setAttribute('role', 'menu');

        var created = createTranslateMenuItem(container, null);
        menu.appendChild(created.wrapper);

        btn.addEventListener('click', function (e) {
            e.preventDefault();
            e.stopPropagation();
            var willOpen = !menu.classList.contains('open');
            closeAllCustomMenus(willOpen ? menu : null);
            menu.classList.toggle('open', willOpen);
            btn.setAttribute('aria-expanded', willOpen ? 'true' : 'false');
        });

        wrap.appendChild(btn);
        wrap.appendChild(menu);

        var bottomBar = findDirectChild(container, '.review-bottom-bar');
        if (bottomBar) {
            var col = document.createElement('div');
            col.className = 'col-auto my-auto pl-1';
            col.setAttribute('data-backloggd-translate-ui', '1');
            col.appendChild(wrap);
            bottomBar.appendChild(col);
            return created.control;
        }

        var actionRow = findDirectChild(container, '.comment-footer, .comment-actions, .comment-bottom-bar');
        if (actionRow) {
            wrap.style.marginLeft = 'auto';
            actionRow.appendChild(wrap);
            return created.control;
        }

        var topBar = findDirectChild(container, '.top-bar, .comment-header');
        if (topBar) {
            var topCol = document.createElement('div');
            topCol.className = 'col-auto my-auto pl-1';
            topCol.setAttribute('data-backloggd-translate-ui', '1');
            topCol.appendChild(wrap);
            topBar.appendChild(topCol);
            return created.control;
        }

        var row = document.createElement('div');
        row.className = 'd-flex justify-content-end mt-1';
        row.setAttribute('data-backloggd-translate-ui', '1');
        row.appendChild(wrap);
        container.appendChild(row);
        return created.control;
    }

    function findDirectChild(container, selector) {
        var matches = container.querySelectorAll(selector);
        for (var i = 0; i < matches.length; i++) {
            if (matches[i].closest(CONTAINER_SELECTOR) === container) {
                return matches[i];
            }
        }
        return null;
    }

    function attachMenus() {
        if (!document.body) {
            return;
        }
        var containers = document.querySelectorAll(CONTAINER_SELECTOR);
        for (var i = 0; i < containers.length; i++) {
            var container = containers[i];
            if (container.dataset.backloggdTranslateAttached === '1') {
                continue;
            }
            var bodyEl = resolveBodyForContainer(container);
            if (!hasAnyEligibleOrTranslatedText(bodyEl)) {
                continue;
            }
            container.dataset.backloggdTranslateAttached = '1';
            containerBodyMap.set(container, bodyEl);
            attachedContainers.add(container);

            var existingMenu = findItemDropdownMenu(container);
            var control;
            if (existingMenu) {
                var existingItem = existingMenu.querySelector('[data-backloggd-translate-item="1"]');
                if (existingItem) {
                    control = existingItem;
                } else {
                    var created = createTranslateMenuItem(container, existingMenu);
                    existingMenu.appendChild(created.wrapper);
                    control = created.control;
                }
            } else {
                control = injectCustomMenuButton(container);
            }
            menuItemByContainer.set(container, control);
            updateContainerMenuLabel(container);
        }
    }

    function updateContainerMenuLabel(container) {
        var control = menuItemByContainer.get(container);
        if (!control) {
            return;
        }
        var pending = containerPendingCounts.get(container) || 0;
        if (pending > 0) {
            control.textContent = labels.translating;
            return;
        }
        var bodyEl = containerBodyMap.get(container) || container;
        control.textContent = isRootTranslated(bodyEl) ? labels.showOriginal : labels.translate;
    }

    function syncAllMenuLabels() {
        attachedContainers.forEach(function (container) {
            if (!container.isConnected) {
                attachedContainers.delete(container);
                return;
            }
            updateContainerMenuLabel(container);
        });
    }

    function toggleContainer(container) {
        if ((containerPendingCounts.get(container) || 0) > 0) {
            return;
        }
        var bodyEl = containerBodyMap.get(container) || resolveBodyForContainer(container);
        if (isRootTranslated(bodyEl)) {
            manuallyRestored.add(container);
            restoreRoot(bodyEl);
            updateContainerMenuLabel(container);
            return;
        }
        manuallyRestored.delete(container);
        containerHadChanges.set(container, false);
        var batchCount = scanRoot(bodyEl, false, container);
        if (batchCount === 0) {
            updateContainerMenuLabel(container);
        }
    }

    function scanRoot(root, respectManualRestore, ownerContainer) {
        if (!root || !window.BackloggdTranslate || !bridgeToken) {
            return 0;
        }
        var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
        var entries = [];
        var node;
        while ((node = walker.nextNode()) !== null) {
            if (!isEligibleTextNode(node, respectManualRestore)) {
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
            return 0;
        }

        var batchEntries = [];
        var uniqueTexts = [];
        var textToIndex = Object.create(null);
        var batchChars = 0;
        var batchCount = 0;

        function flushBatch() {
            if (uniqueTexts.length === 0) {
                return;
            }
            var requestId = ++nextRequestId;
            batchCount++;
            if (ownerContainer) {
                containerPendingCounts.set(
                        ownerContainer, (containerPendingCounts.get(ownerContainer) || 0) + 1);
                updateContainerMenuLabel(ownerContainer);
            }
            pendingBatches.set(requestId, {
                entries: batchEntries,
                ownerContainer: ownerContainer
            });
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
        return batchCount;
    }

    function apply(requestId, translationsJson) {
        var batch = pendingBatches.get(requestId);
        pendingBatches.delete(requestId);
        if (!batch) {
            return;
        }
        var entries = batch.entries;
        for (var i = 0; i < entries.length; i++) {
            inFlight.delete(entries[i].node);
        }

        var translations = null;
        try {
            translations = JSON.parse(translationsJson);
        } catch (e) {
            translations = null;
        }

        var changedAny = false;
        if (Array.isArray(translations)) {
            for (var j = 0; j < entries.length; j++) {
                var entry = entries[j];
                var node = entry.node;
                if (!node.isConnected) {
                    continue;
                }
                if (!autoEnabled && !batch.ownerContainer) {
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
                changedAny = true;
            }
        }

        if (batch.ownerContainer) {
            var remaining = Math.max(0, (containerPendingCounts.get(batch.ownerContainer) || 1) - 1);
            containerPendingCounts.set(batch.ownerContainer, remaining);
            if (changedAny) {
                containerHadChanges.set(batch.ownerContainer, true);
            }
            updateContainerMenuLabel(batch.ownerContainer);
        } else if (changedAny) {
            syncAllMenuLabels();
        }
    }

    function restoreRoot(root) {
        if (!root) {
            return;
        }
        var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
        var node;
        while ((node = walker.nextNode()) !== null) {
            if (originals.has(node)) {
                node.nodeValue = originals.get(node);
                originals.delete(node);
                translatedValues.delete(node);
                translatedNodes.delete(node);
            }
        }
    }

    function restoreAll() {
        if (domTimer !== null) {
            clearTimeout(domTimer);
            domTimer = null;
        }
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
        manuallyRestored = new WeakSet();
        syncAllMenuLabels();
    }

    function init(token, enableAuto, customLabels) {
        bridgeToken = token;
        autoEnabled = !!enableAuto;
        if (customLabels) {
            if (customLabels.translate) labels.translate = customLabels.translate;
            if (customLabels.showOriginal) labels.showOriginal = customLabels.showOriginal;
            if (customLabels.translating) labels.translating = customLabels.translating;
        }
        observer.disconnect();
        if (document.body) {
            observer.observe(document.body, {childList: true, subtree: true});
        }
        attachMenus();
        if (autoEnabled) {
            scanRoot(document.body, true, null);
        }
    }

    function setAutoEnabled(enableAuto) {
        autoEnabled = !!enableAuto;
        if (autoEnabled) {
            manuallyRestored = new WeakSet();
            attachMenus();
            scanRoot(document.body, true, null);
        } else {
            restoreAll();
        }
    }

    window.__backloggdTranslate = {
        init: init,
        setAutoEnabled: setAutoEnabled,
        apply: apply,
        restore: restoreAll
    };
})();
