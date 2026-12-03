package com.lightreader.ui.reader

/**
 * The reading engine running inside the WebView.
 *
 * Rules that came out of real device feedback:
 *
 * * **Geometry is measured in fractional CSS pixels** (`getBoundingClientRect`), never in the
 *   rounded `clientWidth`. A rounded page width drifts by a fraction of a pixel per turn, which is
 *   exactly the "page does not fit after turning" artefact on high density screens.
 * * **The page count comes from the content itself** - the union of the element rects - instead of
 *   `scrollWidth`, which reports a trailing column gap and would create a phantom blank page.
 * * **Page turns move the content with `transform`**, so a page can never stop half way and the
 *   animation runs on the compositor.
 * * **Continuous scrolling uses the platform scroller**, with margins applied to the content (the
 *   reader surface is fixed positioned, so body padding would have no effect at all), and pulling
 *   past the bottom asks the host for the next chapter.
 */
object ReaderScript {

    fun build(
        chapterIndex: Int,
        paged: Boolean,
        initialOffset: Int,
        horizontalPaddingPx: Int,
        verticalPaddingPx: Int,
        nextChapterTitle: String?,
        previousChapterTitle: String?,
        twoUp: Boolean,
    ): String = """
        (function () {
          'use strict';
          /**
           * Stage reporting for the host log. A reading surface that never reports "ready" is
           * invisible from the outside, so every bootstrap step says where it got to.
           */
          function diag(stage, extra) {
            try {
              // Kept on the page as well: the host can read it back through the evaluation
              // channel even when the JavaScript bridge itself is not reachable.
              window.__lrDiag = window.__lrDiag || [];
              window.__lrDiag.push(stage + (extra === undefined || extra === null ? '' : ':' + extra));
            } catch (error) {
              // Diagnostics must never break reading.
            }
            if (!window.LrBridge || !LrBridge.onMetrics) {
              try {
                window.__lrDiag.push('no-bridge');
              } catch (innerError) {
                // ignore
              }
              return;
            }
            try {
              LrBridge.onMetrics(JSON.stringify({
                stage: stage,
                ready: ready,
                w: Math.round(viewportWidth()),
                h: Math.round(viewportHeight()),
                state: document.readyState,
                extra: extra === undefined || extra === null ? null : String(extra)
              }));
            } catch (error) {
              try {
                window.__lrDiag.push('bridge-error:' + error);
              } catch (innerError) {
                // ignore
              }
            }
          }
          window.addEventListener('error', function (event) {
            diag('script-error', event.message + ' @' + event.lineno + ':' + event.colno);
          });
          var REQUESTED_PAGED = $paged;
          var CHAPTER = $chapterIndex;
          var H_PAD = $horizontalPaddingPx;
          var V_PAD = $verticalPaddingPx;
          var PULL_THRESHOLD = 112;
          var TURN_MS = 230;
          var RELEASE_MS = 220;
          var MOTION_CURVE = ' cubic-bezier(0.2, 0.72, 0.25, 1)';
          /** How close to the end still counts as "at the end"; fractional layout needs slack. */
          var BOTTOM_SLACK = 8;
          var NEXT_TITLE = '${escapeJs(nextChapterTitle.orEmpty())}';
          var PREV_TITLE = '${escapeJs(previousChapterTitle.orEmpty())}';
          var TWO_UP = $twoUp;

          var view = document.getElementById('lr-view');
          var content = document.getElementById('lr-content');
          /** Chapter labels that slide in from the edges while the reader pulls past a boundary. */
          var edgeNext = document.getElementById('lr-edge-next');
          var edgePrev = document.getElementById('lr-edge-prev');

          var paged = REQUESTED_PAGED;
          var columnMode = false;
          /** Distance between two adjacent columns, measured from the real layout. */
          var columnStride = 1;
          /** Distance between two pages = columns per page x column stride. */
          var stride = 1;
          var columnsPerPage = 1;
          var requestedColumnWidth = 0;
          var requestedGap = 0;
          var pages = 1;
          var page = 0;
          var pendingOffset = $initialOffset;
          var lastSentOffset = -1;
          var lastSentPage = -1;
          var endReported = false;
          var startReported = false;
          var textIndex = [];
          var totalChars = 1;
          var cachedOffset = 0;
          var ready = false;
          var hasNext = NEXT_TITLE.length > 0;
          var hasPrev = PREV_TITLE.length > 0;
          var shortChapter = false;
          var pullThreshold = PULL_THRESHOLD;
          var settleTimer = null;
          var gesture = null;
          var scrollGesture = null;
          var dragFrame = null;
          var handingOver = false;
          /**
           * When the reader turns past the last page this holds the time of the prompt. The first
           * attempt only *asks* ("one more turn to continue"); the chapter changes on the second,
           * deliberate turn. Reaching the end of a chapter must never yank the reader out of the
           * text on its own - that is what made the reader unusable.
           */
          var endPromptAt = 0;
          var startPromptAt = 0;
          var END_PROMPT_WINDOW = 6000;

          function viewportWidth() {
            var rect = view.getBoundingClientRect();
            return Math.max(1, rect.width || view.clientWidth);
          }

          function viewportHeight() {
            var rect = view.getBoundingClientRect();
            return Math.max(1, rect.height || view.clientHeight);
          }

          function layoutReady() {
            return viewportWidth() > 40 && viewportHeight() > 40;
          }

          // ------------------------------------------------------------ text index

          function buildTextIndex() {
            textIndex = [];
            var walker = document.createTreeWalker(content, NodeFilter.SHOW_TEXT, null);
            var cursor = 0;
            var node = walker.nextNode();
            while (node) {
              var value = node.nodeValue ? node.nodeValue : '';
              // Whitespace between block elements is not a position a reader can be put back to:
              // indexing it made the engine "restore" onto the blank line after a full page
              // picture, which is a page further on - the chapter looked like it had jumped.
              var length = value.replace(/\s+/g, '').length > 0 ? value.length : 0;
              if (length > 0) {
                node.__lrStart = cursor;
                textIndex.push({ node: node, start: cursor, end: cursor + length });
                cursor += length;
              } else {
                node.__lrStart = undefined;
              }
              node = walker.nextNode();
            }
            totalChars = Math.max(1, cursor);
          }

          function nodeForOffset(offset) {
            var low = 0;
            var high = textIndex.length - 1;
            while (low <= high) {
              var middle = (low + high) >> 1;
              var entry = textIndex[middle];
              if (offset < entry.start) high = middle - 1;
              else if (offset > entry.end) low = middle + 1;
              else return entry;
            }
            return high >= 0 ? textIndex[high] : null;
          }

          // ------------------------------------------------------------ layout

          function baseViewStyles() {
            view.style.position = 'fixed';
            view.style.top = '0';
            view.style.left = '0';
            view.style.right = '0';
            view.style.bottom = '0';
          }

          function naturalMode() {
            baseViewStyles();
            view.style.overflowY = 'auto';
            view.style.overflowX = 'hidden';
            view.style.overscrollBehaviorY = 'none';
            view.style.touchAction = 'auto';
            content.style.transition = 'none';
            content.style.transform = 'none';
            content.classList.remove('lr-turning');
            content.style.removeProperty('--lr-page-h');
            content.style.removeProperty('column-width');
            content.style.removeProperty('column-gap');
            content.style.removeProperty('height');
            content.style.removeProperty('margin-top');
            // The surface is fixed positioned, so the side margins have to live on the content.
            content.style.paddingLeft = H_PAD + 'px';
            content.style.paddingRight = H_PAD + 'px';
            content.style.paddingTop = V_PAD + 'px';
            content.style.paddingBottom = V_PAD + 'px';
            paged = false;
            columnMode = false;
            stride = viewportHeight();
          }

          function applyColumnLayout() {
            baseViewStyles();
            view.style.overflowY = 'hidden';
            view.style.overflowX = 'hidden';
            view.style.touchAction = 'pan-y';
            content.style.transition = 'none';

            var width = viewportWidth();
            var height = viewportHeight();
            // Side margins are container padding, not column geometry: Chromium makes the columns
            // fill the whole content box, so padding is the only way to inset the text in paged
            // mode. The column gap then separates the columns inside that inset area.
            var innerGap = H_PAD * 2;
            columnsPerPage = (TWO_UP && width >= 560) ? 2 : 1;
            content.style.paddingLeft = H_PAD + 'px';
            content.style.paddingRight = H_PAD + 'px';
            var available = Math.max(80, width - H_PAD * 2);
            var columnWidth = columnsPerPage === 2
              ? Math.max(60, (available - innerGap) / 2)
              : available;
            requestedColumnWidth = columnWidth;
            requestedGap = innerGap;

            content.style.setProperty('--lr-page-h', Math.max(1, height - V_PAD * 2) + 'px');
            content.style.paddingTop = '0px';
            content.style.paddingBottom = '0px';
            content.style.height = Math.max(1, height - V_PAD * 2) + 'px';
            content.style.marginTop = V_PAD + 'px';
            content.style.columnWidth = columnWidth + 'px';
            content.style.columnGap = innerGap + 'px';
            content.style.columnFill = 'auto';
            content.style.transform = 'translate3d(0px, 0px, 0px)';
          }

          /**
           * Reads the column geometry back from the DOM instead of trusting the requested values:
           * a browser may stretch the columns so that they fill the container exactly, which makes
           * the used column width differ from the requested one. Deriving the page stride from the
           * measurement is what keeps every page aligned on every screen ratio.
           */
          function measureColumns() {
            var rect = content.getBoundingClientRect();
            var lefts = [];
            var children = content.children;
            for (var i = 0; i < children.length && lefts.length < 4; i++) {
              var childRect = children[i].getBoundingClientRect();
              if (childRect.width <= 0 && childRect.height <= 0) continue;
              var left = Math.round((childRect.left - rect.left) * 100) / 100;
              var known = false;
              for (var j = 0; j < lefts.length; j++) {
                if (Math.abs(lefts[j] - left) < 1) known = true;
              }
              if (!known) lefts.push(left);
            }
            lefts.sort(function (a, b) { return a - b; });
            columnStride = (lefts.length >= 2 && lefts[1] - lefts[0] > 20)
              ? lefts[1] - lefts[0]
              : requestedColumnWidth + requestedGap;
            stride = Math.max(1, columnsPerPage * columnStride);
          }

          /** Page count from measured column indexes rather than an estimated width. */
          function measurePages() {
            var rect = content.getBoundingClientRect();
            var maxLeft = 0;
            var maxRight = 0;
            var children = content.children;
            for (var i = 0; i < children.length; i++) {
              var childRect = children[i].getBoundingClientRect();
              if (childRect.width <= 0 && childRect.height <= 0) continue;
              var left = childRect.left - rect.left;
              var right = childRect.right - rect.left;
              if (left > maxLeft) maxLeft = left;
              if (right > maxRight) maxRight = right;
            }
            if (maxRight <= 0) maxRight = content.scrollWidth;
            var lastColumnByLeft = Math.round(maxLeft / columnStride) + 1;
            var lastColumnByRight = Math.ceil(maxRight / columnStride);
            var totalColumns = Math.max(1, Math.max(lastColumnByLeft, lastColumnByRight));
            pages = Math.max(1, Math.ceil(totalColumns / columnsPerPage));
          }

          /**
           * Right (paged) or bottom (scrolling) edge of the content, measured from the union of
           * the element rects. A fragmented paragraph reports the union of its fragments, so the
           * last column that actually holds text is what we count.
           */
          function contentExtent() {
            var rect = content.getBoundingClientRect();
            var maxRight = 0;
            var maxBottom = 0;
            var children = content.children;
            for (var i = 0; i < children.length; i++) {
              var childRect = children[i].getBoundingClientRect();
              if (childRect.width <= 0 && childRect.height <= 0) continue;
              var right = childRect.right - rect.left;
              var bottom = childRect.bottom - rect.top;
              if (right > maxRight) maxRight = right;
              if (bottom > maxBottom) maxBottom = bottom;
            }
            if (maxRight <= 0) maxRight = content.scrollWidth;
            if (maxBottom <= 0) maxBottom = content.scrollHeight;
            var viewOverflow = view.scrollWidth;
            if (viewOverflow > maxRight) maxRight = viewOverflow;
            return paged ? maxRight : maxBottom;
          }

          function measure() {
            if (!layoutReady()) return false;
            if (!REQUESTED_PAGED) {
              naturalMode();
              shortChapter = view.scrollHeight <= viewportHeight() + 4;
              // Kept for the metrics: a short chapter is one that simply cannot scroll. There is no
              // passive prompt any more - the reader pulls the chapter label in by hand.
              pullThreshold = shortChapter ? 100 : PULL_THRESHOLD;
              ready = true;
              return true;
            }
            paged = true;
            applyColumnLayout();
            measureColumns();
            var extent = contentExtent();
            var computed = window.getComputedStyle ? window.getComputedStyle(content) : null;
            var declared = computed
              ? ((computed.columnWidth && computed.columnWidth !== 'auto') ||
                 (computed.columnCount && computed.columnCount !== 'auto'))
              : false;
            var columns = declared || extent > viewportWidth() * 1.05;
            if (!columns) {
              // A WebView that will not build columns is not worth fighting: read continuously.
              naturalMode();
              ready = true;
              return true;
            }
            columnMode = true;
            paged = true;
            measurePages();
            ready = true;
            page = Math.max(0, Math.min(pages - 1, page));
            applyPosition(pageTop(page), false);
            return true;
          }

          function translatePage(pixels) {
            content.style.transform = 'translate3d(' + (-Math.round(pixels * 1000) / 1000) + 'px, 0px, 0px)';
          }

          function stopSettling() {
            if (settleTimer !== null) window.clearTimeout(settleTimer);
            settleTimer = null;
          }

          function applyPosition(pixels, animate) {
            if (!paged) {
              view.scrollTop = pixels;
              return;
            }
            stopSettling();
            if (animate) {
              content.classList.add('lr-turning');
              content.style.transition = 'transform ' + TURN_MS + 'ms' + MOTION_CURVE;
            } else {
              content.style.transition = 'none';
              content.classList.remove('lr-turning');
            }
            translatePage(pixels);
          }

          function pageTop(index) {
            return Math.max(0, Math.min(pages - 1, index)) * stride;
          }

          function goToPage(index, animate) {
            if (handingOver) return;
            var target = Math.max(0, Math.min(pages - 1, index));
            if (target !== page && (endPromptAt || startPromptAt)) {
              endPromptAt = 0;
              startPromptAt = 0;
              hideEdges();
            }
            page = target;
            applyPosition(pageTop(page), animate);
            if (animate) scheduleSettle();
            else report();
          }

          function scheduleSettle() {
            stopSettling();
            settleTimer = window.setTimeout(function () {
              settleTimer = null;
              content.classList.remove('lr-turning');
              report();
            }, TURN_MS + 35);
          }

          // Sample a running turn once, when a new swipe claims it. Starting from the visible
          // position keeps a fast second gesture from jumping to the previous animation's target.
          function interruptTurn() {
            var position = pageTop(page);
            var transform = window.getComputedStyle(content).transform;
            if (transform && transform.indexOf('matrix') === 0) {
              var values = transform.slice(transform.indexOf('(') + 1, -1).split(',');
              var x = Number(values[values.length === 16 ? 12 : 4]);
              if (isFinite(x)) position = -x;
            }
            stopSettling();
            content.classList.add('lr-turning');
            content.style.transition = 'none';
            return position;
          }

          // ------------------------------------------------------------ position

          function currentOffset() {
            var x = Math.min(H_PAD + 6, viewportWidth() - 2);
            var y = Math.min(V_PAD + 6, viewportHeight() - 2);
            var range = null;
            try {
              range = document.caretRangeFromPoint(x, y);
            } catch (error) {
              range = null;
            }
            if (!range || !range.startContainer) return cachedOffset;
            var node = range.startContainer;
            if (node.nodeType !== 3) return cachedOffset;
            var start = typeof node.__lrStart === 'number' ? node.__lrStart : 0;
            cachedOffset = start + range.startOffset;
            return cachedOffset;
          }

          function pixelsForOffset(offset) {
            if (!offset || offset <= 0) return 0;
            var entry = nodeForOffset(offset);
            if (!entry) return 0;
            var localOffset = Math.max(0, Math.min(entry.end - entry.start, offset - entry.start));
            var range = document.createRange();
            range.setStart(entry.node, localOffset);
            range.setEnd(entry.node, localOffset);
            var rect = range.getBoundingClientRect();
            if (rect.width === 0 && rect.height === 0 && entry.node.parentElement) {
              rect = entry.node.parentElement.getBoundingClientRect();
            }
            if (paged) {
              var contentLeft = content.getBoundingClientRect().left;
              return Math.max(0, rect.left - contentLeft);
            }
            var contentTop = content.getBoundingClientRect().top;
            return Math.max(0, rect.top - contentTop + view.scrollTop - V_PAD);
          }

          function report() {
            if (!ready || handingOver || settleTimer !== null || (gesture && gesture.moved)) return;
            var offset = currentOffset();
            if (page === lastSentPage && Math.abs(offset - lastSentOffset) < 6 && lastSentOffset >= 0) return;
            lastSentOffset = offset;
            lastSentPage = page;
            if (window.LrBridge) {
              var fraction = Math.max(0, Math.min(1, offset / totalChars));
              LrBridge.onLocation(CHAPTER, offset, fraction, pages, page);
            }
          }

          function reportEnd() {
            // The host owns the chapter list, so the engine reports the end even when it does not
            // know about a next chapter (its knowledge can lag behind a background index).
            if (endReported) return;
            endReported = true;
            if (!window.LrBridge) return;
            var state = '';
            try {
              state = JSON.stringify({
                mode: paged ? 'paged' : 'scroll',
                page: page,
                pages: pages,
                offset: currentOffset(),
                chars: totalChars,
                scrollTop: Math.round(view.scrollTop),
                scrollHeight: view.scrollHeight,
                clientHeight: view.clientHeight,
                short: shortChapter,
                ready: ready
              });
            } catch (error) {
              state = 'n/a';
            }
            LrBridge.onReachEnd(state);
          }

          /** Mirror of [reportEnd]: the reader pulled backwards past the beginning of the chapter. */
          function reportStart() {
            if (startReported) return;
            startReported = true;
            if (!window.LrBridge) return;
            var state = '';
            try {
              state = JSON.stringify({
                mode: paged ? 'paged' : 'scroll',
                page: page,
                pages: pages,
                offset: currentOffset(),
                chars: totalChars,
                scrollTop: Math.round(view.scrollTop),
                scrollHeight: view.scrollHeight,
                clientHeight: view.clientHeight,
                ready: ready
              });
            } catch (error) {
              state = 'n/a';
            }
            LrBridge.onReachStart(state);
          }

          // ------------------------------------------------------------ chapter edges

          /** Slide the title in from its own edge, at the same pace as the resisted pull. */
          function applyEdge(edge, progress) {
            if (!edge) return;
            var clamped = Math.max(0, Math.min(1, progress || 0));
            var direction = edge === edgePrev ? -1 : 1;
            edge.style.opacity = String(clamped);
            edge.style.transform = 'translate3d(0, ' + (direction * (1 - clamped) * 100) + '%, 0)';
          }

          function hideEdges() {
            applyEdge(edgeNext, 0);
            applyEdge(edgePrev, 0);
          }

          function edgeMotion(edge, duration) {
            if (!edge) return;
            edge.style.transition = duration
              ? 'transform ' + duration + 'ms' + MOTION_CURVE + ', opacity ' + duration + 'ms ease-out'
              : 'none';
          }

          function handOver(edge, reportBoundary) {
            if (handingOver) return;
            handingOver = true;
            stopSettling();
            if (edge === edgeNext && !hasNext) {
              // The background TXT index can still discover the next chapter. Ask the host
              // without fading out when we have no visible target to hand over to.
              reportBoundary();
              handingOver = false;
              return;
            }
            endPromptAt = 0;
            startPromptAt = 0;
            edgeMotion(edge, 100);
            applyEdge(edge, 1);
            content.style.transition = 'opacity 100ms ease-out';
            content.style.opacity = '0';
            window.setTimeout(reportBoundary, 105);
          }

          function reportEdge(stage, progress) {
            diag(stage, 'p=' + Math.round((progress || 0) * 100) / 100);
          }

          /**
           * The reader tried to turn past the last page. First attempt: the next chapter label
           * slides in and stays for a moment. Second attempt within [END_PROMPT_WINDOW]: hand over.
           */
          function promptContinue() {
            var now = Date.now();
            if (endPromptAt > 0 && now - endPromptAt < END_PROMPT_WINDOW) {
              handOver(edgeNext, reportEnd);
              return;
            }
            endPromptAt = now;
            applyEdge(edgeNext, 1);
            reportEdge('prompt-next', 1);
            if (stride > 0) {
              var target = -(Math.round((pageTop(page) + stride * 0.08) * 100) / 100);
              applyPosition(-target, true);
              window.setTimeout(function () {
                if (!handingOver && endPromptAt > 0 && !gesture) goToPage(page, true);
              }, TURN_MS);
            }
            window.setTimeout(function () {
              if (endPromptAt > 0 && Date.now() - endPromptAt >= END_PROMPT_WINDOW) {
                endPromptAt = 0;
                hideEdges();
              }
            }, END_PROMPT_WINDOW + 80);
          }

          /** Same idea at the other end: turning back past the first page offers the previous chapter. */
          function promptPrevious() {
            var now = Date.now();
            if (startPromptAt > 0 && now - startPromptAt < END_PROMPT_WINDOW) {
              handOver(edgePrev, reportStart);
              return;
            }
            startPromptAt = now;
            applyEdge(edgePrev, 1);
            reportEdge('prompt-previous', 1);
            if (stride > 0) {
              var target = Math.round((pageTop(page) - stride * 0.08) * 100) / 100;
              applyPosition(-target, true);
              window.setTimeout(function () {
                if (!handingOver && startPromptAt > 0 && !gesture) goToPage(page, true);
              }, TURN_MS);
            }
            window.setTimeout(function () {
              if (startPromptAt > 0 && Date.now() - startPromptAt >= END_PROMPT_WINDOW) {
                startPromptAt = 0;
                hideEdges();
              }
            }, END_PROMPT_WINDOW + 80);
          }

          // ------------------------------------------------------------ navigation

          function nextPage() {
            if (!ready || handingOver) return;
            if (!paged) {
              view.scrollBy({ top: viewportHeight() * 0.92, behavior: 'smooth' });
              return;
            }
            if (page >= pages - 1) {
              // Turning past the last page asks first (see promptContinue).
              promptContinue();
              return;
            }
            goToPage(page + 1, true);
          }

          function prevPage() {
            if (!ready || handingOver) return;
            if (!paged) {
              view.scrollBy({ top: -viewportHeight() * 0.92, behavior: 'smooth' });
              return;
            }
            if (page <= 0) {
              // Backwards past the first page: offer the previous chapter (same two step rule).
              if (hasPrev) promptPrevious();
              return;
            }
            goToPage(page - 1, true);
          }

          function goToOffset(offset) {
            if (!ready) { pendingOffset = offset; return; }
            var pixels = pixelsForOffset(offset);
            if (paged) {
              page = Math.max(0, Math.min(pages - 1, Math.floor(pixels / stride)));
              applyPosition(pageTop(page), false);
            } else {
              view.scrollTop = pixels;
            }
            lastSentOffset = -1;
            report();
          }

          function scrollToId(id) {
            var element = document.getElementById(id);
            if (!element) return false;
            var rect = element.getBoundingClientRect();
            if (paged) {
              var contentLeft = content.getBoundingClientRect().left;
              var pixels = Math.max(0, rect.left - contentLeft);
              page = Math.max(0, Math.min(pages - 1, Math.floor(pixels / stride)));
              applyPosition(pageTop(page), false);
            } else {
              var contentTop = content.getBoundingClientRect().top;
              view.scrollTop = Math.max(0, rect.top - contentTop + view.scrollTop - V_PAD);
            }
            lastSentOffset = -1;
            report();
            return true;
          }

          function highlight(query) {
            var marks = content.querySelectorAll('mark.lr-hit');
            for (var i = 0; i < marks.length; i++) {
              var mark = marks[i];
              var parent = mark.parentNode;
              parent.replaceChild(document.createTextNode(mark.textContent), mark);
              parent.normalize();
            }
            if (!query) { buildTextIndex(); return 0; }
            var needle = query.toLowerCase();
            var walker = document.createTreeWalker(content, NodeFilter.SHOW_TEXT, null);
            var nodes = [];
            var node = walker.nextNode();
            while (node) { nodes.push(node); node = walker.nextNode(); }
            var hits = 0;
            for (var index = 0; index < nodes.length; index++) {
              var textNode = nodes[index];
              var value = textNode.nodeValue || '';
              var lower = value.toLowerCase();
              var found = lower.indexOf(needle);
              if (found < 0) continue;
              var fragment = document.createDocumentFragment();
              var cursor = 0;
              while (found >= 0) {
                if (found > cursor) {
                  fragment.appendChild(document.createTextNode(value.substring(cursor, found)));
                }
                var markElement = document.createElement('mark');
                markElement.className = 'lr-hit';
                markElement.textContent = value.substr(found, needle.length);
                fragment.appendChild(markElement);
                cursor = found + needle.length;
                hits++;
                found = lower.indexOf(needle, cursor);
              }
              if (cursor < value.length) {
                fragment.appendChild(document.createTextNode(value.substring(cursor)));
              }
              textNode.parentNode.replaceChild(fragment, textNode);
            }
            buildTextIndex();
            return hits;
          }

          function refresh() {
            if (handingOver) return;
            if (gesture || scrollGesture) {
              scheduleRefresh();
              return;
            }
            var keep = pendingOffset > 0 ? pendingOffset
              : (settleTimer === null && lastSentOffset > 0 ? lastSentOffset : 0);
            stopSettling();
            var ratio = 0;
            if (!paged && view.scrollHeight > viewportHeight()) {
              ratio = view.scrollTop / Math.max(1, view.scrollHeight - viewportHeight());
            } else if (paged && pages > 1) {
              ratio = page / (pages - 1);
            }
            if (!measure()) return;
            if (!paged) {
              view.scrollTop = ratio > 0
                ? ratio * Math.max(0, view.scrollHeight - viewportHeight())
                : pixelsForOffset(keep);
            } else {
              var target = keep > 0
                ? Math.floor(pixelsForOffset(keep) / Math.max(1, stride))
                : Math.round(ratio * (pages - 1));
              page = Math.max(0, Math.min(pages - 1, target));
              applyPosition(pageTop(page), false);
            }
            lastSentOffset = -1;
            report();
          }

          function cancelGesture() {
            if (handingOver) return;
            var draggedPage = gesture && gesture.moved;
            var edge = scrollGesture && scrollGesture.edge;
            gesture = null;
            scrollGesture = null;
            cancelDragFrame();
            endPromptAt = 0;
            startPromptAt = 0;
            if (draggedPage || paged) goToPage(page, true);
            if (edge) releaseEdge(edge);
            else hideEdges();
          }

          function setNextChapter(title) {
            hasNext = !!title && title.length > 0;
            NEXT_TITLE = title || '';
            if (edgeNext) {
              edgeNext.textContent = hasNext ? ('下一章 · ' + NEXT_TITLE) : '';
              edgeNext.style.display = hasNext ? 'flex' : 'none';
            }
          }

          /** Labels the banner for the chapter *before* this one (pulling down at the top). */
          function setPreviousChapter(title) {
            hasPrev = !!title && title.length > 0;
            PREV_TITLE = title || '';
            if (edgePrev) {
              edgePrev.textContent = hasPrev ? ('上一章 · ' + PREV_TITLE) : '';
              edgePrev.style.display = hasPrev ? 'flex' : 'none';
            }
          }

          /**
           * Restyles the page that is already on screen: replaces the stylesheet, re-measures and
           * puts the reader back where they were. Rebuilding the whole chapter for every tick of a
           * slider re-parsed the HTML and re-decoded every picture - exactly what made the settings
           * sheet stutter on phones.
           */
          function setStyle(cssText, horizontalPad, verticalPad) {
            var styleElement = document.getElementById('lr-style');
            if (styleElement && typeof cssText === 'string') styleElement.textContent = cssText;
            if (typeof horizontalPad === 'number' && horizontalPad >= 0) H_PAD = horizontalPad;
            if (typeof verticalPad === 'number' && verticalPad >= 0) V_PAD = verticalPad;
            buildTextIndex();
            var keep = lastSentOffset > 0 ? lastSentOffset : (pendingOffset > 0 ? pendingOffset : 0);
            var ratio = 0;
            if (!paged && view.scrollHeight > viewportHeight()) {
              ratio = view.scrollTop / Math.max(1, view.scrollHeight - viewportHeight());
            } else if (paged && pages > 1) {
              ratio = page / (pages - 1);
            }
            if (!measure()) return;
            if (keep > 0) {
              goToOffset(keep);
            } else if (ratio > 0) {
              if (paged) {
                page = Math.max(0, Math.min(pages - 1, Math.round(ratio * (pages - 1))));
                applyPosition(pageTop(page), false);
              } else {
                view.scrollTop = ratio * Math.max(0, view.scrollHeight - viewportHeight());
              }
            }
            lastSentOffset = -1;
            report();
            reportMetrics();
          }

          window.LrReader = {
            nextPage: nextPage,
            prevPage: prevPage,
            goToOffset: goToOffset,
            scrollToId: scrollToId,
            highlight: highlight,
            report: report,
            refresh: refresh,
            cancelGesture: cancelGesture,
            setNextChapter: setNextChapter,
            setPreviousChapter: setPreviousChapter,
            setStyle: setStyle,
            pageCount: function () { return pages; },
            metrics: function () {
              return {
                pages: pages,
                page: page,
                offset: currentOffset(),
                chars: totalChars,
                mode: !paged ? 'scroll' : (columnMode ? 'columns' : 'natural'),
                stride: stride,
                transform: content.style.transform,
                hasNext: hasNext,
                ready: ready,
                shortChapter: shortChapter,
                pullThreshold: pullThreshold,
                pages: pages
              };
            }
          };

          /** Sends the measured geometry to the host so real device problems can be diagnosed. */
          function reportMetrics() {
            if (!window.LrBridge || !LrBridge.onMetrics) return;
            try {
              LrBridge.onMetrics(JSON.stringify(window.LrReader.metrics()));
            } catch (error) {
              // Diagnostics only.
            }
          }

          // ------------------------------------------------------------ gestures

          function pointOf(event) {
            if (event.touches && event.touches.length === 1) return event.touches[0];
            if (event.touches && event.touches.length > 1) return null;
            if (event.changedTouches && event.changedTouches.length === 1) return event.changedTouches[0];
            return null;
          }

          function paintDrag() {
            dragFrame = null;
            if (gesture && gesture.moved) {
              translatePage(gesture.position);
            } else if (scrollGesture && scrollGesture.edge) {
              var current = scrollGesture;
              var direction = current.edge === edgePrev ? 1 : -1;
              // Starts close to one-to-one and resists gradually. The title gets its own
              // full travel so it can be read before the chapter changes.
              var distance = 52 * current.pull / (current.pull + 45);
              content.style.transform = 'translate3d(0px, ' + (direction * distance) + 'px, 0px)';
              applyEdge(current.edge, current.pull / pullThreshold);
            }
          }

          function scheduleDragFrame() {
            if (dragFrame === null) dragFrame = window.requestAnimationFrame(paintDrag);
          }

          function cancelDragFrame() {
            if (dragFrame !== null) window.cancelAnimationFrame(dragFrame);
            dragFrame = null;
          }

          function releaseEdge(edge) {
            edgeMotion(edge, RELEASE_MS);
            content.style.transition = 'transform ' + RELEASE_MS + 'ms' + MOTION_CURVE;
            content.style.transform = 'translate3d(0px, 0px, 0px)';
            applyEdge(edge, 0);
          }

          view.addEventListener('touchstart', function (event) {
            if (!ready || handingOver) return;
            var point = pointOf(event);
            if (!point) { cancelGesture(); return; }
            if (paged) {
              gesture = {
                x: point.clientX,
                y: point.clientY,
                time: Date.now(),
                moved: false,
                abandoned: false
              };
            } else {
              var maxScroll = Math.max(0, view.scrollHeight - view.clientHeight);
              scrollGesture = {
                x: point.clientX,
                y: point.clientY,
                time: Date.now(),
                startTop: Math.max(0, Math.min(maxScroll, view.scrollTop)),
                maxScroll: maxScroll,
                moved: false,
                abandoned: false,
                edge: null,
                beyond: 0,
                pull: 0
              };
            }
          }, { passive: true });

          view.addEventListener('touchmove', function (event) {
            var point = pointOf(event);
            if (!point || handingOver) return;
            if (paged) {
              if (!gesture || gesture.abandoned) return;
              var dx = point.clientX - gesture.x;
              var dy = point.clientY - gesture.y;
              if (!gesture.moved) {
                if (Date.now() - gesture.time > 320) { gesture.abandoned = true; return; }
                if (Math.abs(dx) < 8 || Math.abs(dx) < Math.abs(dy)) return;
                gesture.base = interruptTurn();
                gesture.moved = true;
              }
              if (event.cancelable !== false) event.preventDefault();
              var limit = (pages - 1) * stride;
              var position = gesture.base - dx;
              // A short resisted nudge gives feedback at either end without showing a blank page.
              if (position < 0) position = -Math.min(36, -position * 0.2);
              if (position > limit) position = limit + Math.min(36, (position - limit) * 0.2);
              gesture.position = position;
              scheduleDragFrame();
              return;
            }

            var current = scrollGesture;
            if (!current || current.abandoned) return;
            var deltaY = point.clientY - current.y;
            if (!current.moved) {
              if (Date.now() - current.time > 700) { current.abandoned = true; return; }
              if (Math.abs(deltaY) < 6 || Math.abs(deltaY) < Math.abs(point.clientX - current.x)) return;
              current.moved = true;
            }
            if (!current.edge) {
              var top = view.scrollTop;
              if (deltaY < 0 && hasNext && top >= current.maxScroll - BOTTOM_SLACK) {
                current.edge = edgeNext;
              } else if (deltaY > 0 && hasPrev && top <= BOTTOM_SLACK) {
                current.edge = edgePrev;
              } else {
                return;
              }
              edgeMotion(current.edge, 0);
              content.style.transition = 'none';
            }
            if (event.cancelable !== false) event.preventDefault();
            var beyond = current.edge === edgePrev
              ? deltaY - (current.startTop > BOTTOM_SLACK ? current.startTop : 0)
              : -deltaY - (current.maxScroll - current.startTop > BOTTOM_SLACK
                ? current.maxScroll - current.startTop : 0);
            beyond = Math.max(0, beyond);
            // Discard excess travel past the fully revealed title. Keep just a few pixels
            // of tolerance for a finger jittering at release so retreat starts promptly.
            current.pull = Math.max(0, Math.min(pullThreshold + 8, current.pull + beyond - current.beyond));
            current.beyond = beyond;
            scheduleDragFrame();
          }, { passive: false });

          view.addEventListener('touchend', function (event) {
            if (handingOver) return;
            cancelDragFrame();
            if (paged) {
              var current = gesture;
              gesture = null;
              if (!current || !current.moved) return;
              var point = pointOf(event);
              var dx = point ? point.clientX - current.x : 0;
              var threshold = Math.min(stride * 0.18, 68);
              var direction = Math.abs(dx) < threshold ? 0 : (dx < 0 ? 1 : -1);
              var target = page + direction;
              if (target < 0 || target > pages - 1) {
                if (direction > 0) promptContinue();
                else if (hasPrev) promptPrevious();
                else goToPage(page, true);
              } else {
                goToPage(target, true);
              }
              return;
            }
            var currentScroll = scrollGesture;
            scrollGesture = null;
            if (!currentScroll || !currentScroll.edge) return;
            var edge = currentScroll.edge;
            // Confirm only on release. Pulling back above the threshold cancels, even if the
            // title was fully revealed earlier during the same gesture.
            if (currentScroll.pull >= pullThreshold) {
              handOver(edge, edge === edgePrev ? reportStart : reportEnd);
            } else {
              releaseEdge(edge);
            }
          }, { passive: true });

          view.addEventListener('touchcancel', cancelGesture, { passive: true });

          // ------------------------------------------------------------ lifecycle

          var scrollTimer = null;
          view.addEventListener('scroll', function () {
            if (!ready || paged || handingOver) return;
            if (scrollTimer) window.clearTimeout(scrollTimer);
            scrollTimer = window.setTimeout(function () {
              report();
            }, 160);
          }, { passive: true });

          function start() {
            // The engine can be booted from more than one place (DOM ready, window load, the late
            // fallback); starting twice would report "ready" twice and re-measure for nothing.
            if (ready) return;
            diag('start');
            buildTextIndex();
            // Labels come from the chapter titles the page was built with; the host can refine them
            // later through setNextChapter / setPreviousChapter.
            setNextChapter(NEXT_TITLE);
            setPreviousChapter(PREV_TITLE);
            var measured = measure();
            diag('measure', measured);
            if (!measured) {
              window.setTimeout(start, 60);
              return;
            }
            if (pendingOffset > 0) {
              goToOffset(pendingOffset);
              pendingOffset = 0;
            }
            lastSentOffset = -1;
            report();
            if (window.LrBridge) LrBridge.onReady(pages, page);
            reportMetrics();
          }

          var refreshTimer = null;
          function scheduleRefresh() {
            if (refreshTimer) window.clearTimeout(refreshTimer);
            refreshTimer = window.setTimeout(function () {
              refreshTimer = null;
              if (ready) refresh();
            }, 140);
          }

          /**
           * Web fonts and late images change how the text flows, which changes the page grid.
           * Measuring before they settle is what leaves a reader with pages that do not match the
           * text, so the engine waits for the fonts and re-measures when images arrive.
           */
          function startWhenFontsReady() {
            var started = false;
            function go() {
              if (started) return;
              started = true;
              diag('fonts-ready');
              start();
            }
            if (document.fonts && document.fonts.ready && document.fonts.ready.then) {
              document.fonts.ready.then(go, go);
              window.setTimeout(go, 700);
            } else {
              go();
            }
          }

          content.addEventListener('load', function (event) {
            var target = event.target;
            if (target && target.tagName === 'IMG') scheduleRefresh();
          }, true);

          var booted = false;
          function boot() {
            if (booted) return;
            booted = true;
            diag('boot', document.readyState);
            window.setTimeout(startWhenFontsReady, 0);
          }
          if (document.readyState === 'complete' || document.readyState === 'interactive') {
            window.setTimeout(boot, 0);
          } else {
            // Both events are watched: some WebViews finish parsing the document without ever
            // dispatching a window `load`, which left the reading surface measured but never
            // started - no page turns, no position reporting, nothing.
            document.addEventListener('DOMContentLoaded', boot, false);
            window.addEventListener('load', boot, false);
          }
          window.addEventListener('resize', function () {
            if (!ready) return;
            window.setTimeout(refresh, 60);
          }, false);
          window.setTimeout(function () { if (!ready) { diag('late-start'); start(); } }, 400);
        })();
    """.trimIndent()

    /** Minimal escaping for the single quoted JavaScript string that carries a chapter title. */
    private fun escapeJs(value: String): String = value
        .replace("\\", "\\\\")
        .replace("'", "\\'")
        .replace("\n", " ")
        .replace("\r", " ")
        .replace("</", "<\\/")
}
