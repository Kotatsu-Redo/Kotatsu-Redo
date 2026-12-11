package org.koitharu.kotatsu.reader.text

/**
 * The one script that runs inside a chapter. It talks to the app through `KRBridge` (see [TextReaderBridge]) and is
 * driven by the app through `window.KR`.
 *
 * It works in two layouts: scrolling, where the position is the vertical scroll, and pages, where the chapter is laid
 * out in columns one screen wide (see [TextReaderStyle]) and the position is the horizontal scroll, always a multiple
 * of the screen width. The sums of the page layout are written down in [TextPaging].
 *
 * Text can also run vertically (Japanese and Chinese books): the lines then run down the screen and follow each other
 * from right to left. Scrolling then goes sideways, to the left. A page is a column that is as high as the screen and as
 * wide as the screen (see [TextReaderStyle]); the columns of vertical text are stacked down the document, so pages
 * follow each other downwards in the document, while the reader's taps and swipes turn them the way the book reads.
 *
 * Vertical text in the scrolling layout is not scrolled by the page itself: the WebView cannot move a page whose scroll
 * runs into negative numbers (it opens at the end of the chapter and ignores every scroll call). The content of the
 * body is put into a container that is as big as the screen and scrolls sideways by itself; every sideways scroll of
 * that layout goes through the container, and nothing there is measured with window.innerWidth. No text is added, so the
 * blocks and the offsets in them stay as they were.
 *
 * It keeps no JavaScript dollar signs and no backslashes, so that it can sit in a Kotlin raw string unchanged.
 */
object TextReaderScript {

	const val SOURCE = """
(function () {
  'use strict';
  var blocks = Array.prototype.slice.call(document.querySelectorAll('[data-kr-b]'));
  var started = false;
  var touched = false;
  var revealed = false;
  var timer = 0;
  var lastSent = 0;
  var target = null;
  var lastPosition = { block: 0, offset: 0 };
  var paged = false;
  // Vertical text: decided from the setting, the book's package and the book's own style sheet
  var vertical = false;
  var dirMode = 'auto';
  var bookHint = false;
  var bookCssVertical = false;
  var hasPrev = false;
  var hasNext = false;
  var speakingBlock = -1;
  var swipe = null;
  var resizeTimer = 0;
  var auto = { on: false, speed: 0, acc: 0, last: 0, ease: 0, resumeAt: 0, touching: false, raf: 0 };

  function reveal() {
    if (!revealed) {
      revealed = true;
      document.documentElement.style.visibility = 'visible';
    }
  }
  // Never leave the reader staring at a blank page if the app does not answer
  setTimeout(reveal, 3000);

  function scroller() {
    return document.scrollingElement || document.documentElement;
  }

  // The container that scrolls vertical text in the scrolling layout; null in every other layout
  var vsWrap = null;

  // Where the sideways scroll is: the container's, or the page's. In the container 0 is the start of the text, at the
  // right, and the further into the text the more negative it gets
  function scrollXNow() {
    return vsWrap ? vsWrap.scrollLeft : window.pageXOffset;
  }

  function scrollXTo(x, smooth) {
    if (vsWrap) {
      if (smooth) {
        vsWrap.scrollTo({ left: x, top: 0, behavior: 'smooth' });
      } else {
        vsWrap.scrollLeft = x;
      }
    } else if (smooth) {
      window.scrollTo({ left: x, top: 0, behavior: 'smooth' });
    } else {
      window.scrollTo(x, 0);
    }
  }

  function scrollXBy(dx, smooth) {
    if (vsWrap) {
      vsWrap.scrollBy({ left: dx, top: 0, behavior: smooth ? 'smooth' : 'auto' });
    } else {
      window.scrollBy({ left: dx, top: 0, behavior: smooth ? 'smooth' : 'auto' });
    }
  }

  // Puts the content of the body into the scrolling container for vertical text in the scrolling layout, and takes it
  // out again for every other layout. Nodes are moved, not copied, so the blocks stay the same elements
  function syncWrapper() {
    var want = vertical && !paged;
    var body = document.body;
    document.documentElement.classList.toggle('kr-vs', want);
    if (want && !vsWrap) {
      var wrap = document.createElement('div');
      wrap.id = 'kr-vs';
      var nodes = Array.prototype.slice.call(body.childNodes);
      body.insertBefore(wrap, body.firstChild);
      nodes.forEach(function (node) {
        if (node.nodeName !== 'SCRIPT') {
          wrap.appendChild(node);
        }
      });
      wrap.addEventListener('scroll', schedule, { passive: true });
      vsWrap = wrap;
      window.scrollTo(0, 0);
    } else if (!want && vsWrap) {
      var old = vsWrap;
      vsWrap = null;
      while (old.firstChild) {
        body.insertBefore(old.firstChild, old);
      }
      body.removeChild(old);
    }
  }

  function atEnd() {
    if (vsWrap) {
      return Math.abs(vsWrap.scrollLeft) + vsWrap.clientWidth >= vsWrap.scrollWidth - 2;
    }
    if (vertical) {
      // The text runs off to the left, and the scroll position is negative there
      return Math.abs(window.pageXOffset) + viewWidth() >= scroller().scrollWidth - 2;
    }
    return window.innerHeight + window.pageYOffset >= scroller().scrollHeight - 2;
  }

  function textLength(element) {
    return (element.textContent || '').length;
  }

  // ---- pages -------------------------------------------------------------------------------------------------

  // The width of what is on screen. Not innerWidth: with the columns running off to the right the browser widens
  // its layout viewport to several screens (1982 against 495 on a test phone), which made every page turn jump
  // four pages and every tap count as one on the left
  function viewWidth() {
    if (vsWrap) {
      // The container is as wide as the screen; innerWidth would be the whole strip of text here
      return Math.max(vsWrap.getBoundingClientRect().width, 1);
    }
    // Fractional where it can be (495.48, not 495): pages sit that far apart, and a rounded width drifts a page aside
    var visual = window.visualViewport ? window.visualViewport.width : 0;
    return Math.max(visual || document.documentElement.clientWidth || (vertical ? 1 : window.innerWidth), 1);
  }

  function viewHeight() {
    var visual = window.visualViewport ? window.visualViewport.height : 0;
    return Math.max(visual || document.documentElement.clientHeight || window.innerHeight, 1);
  }

  // How far apart the pages are: a screen width, or for vertical text a screen height, as its pages lie below each other
  function pageWidth() {
    return vertical ? viewHeight() : viewWidth();
  }

  function pageScroll() {
    return vertical ? window.pageYOffset : window.pageXOffset;
  }

  function pageCount() {
    var length = vertical ? scroller().scrollHeight : scroller().scrollWidth;
    return Math.max(1, Math.ceil((length - 2) / pageWidth()));
  }

  function currentPage() {
    return Math.min(Math.max(0, Math.round(pageScroll() / pageWidth())), pageCount() - 1);
  }

  function showPage(index) {
    var last = pageCount() - 1;
    index = Math.min(Math.max(0, index), last);
    if (vertical) {
      window.scrollTo(0, index * pageWidth());
    } else {
      window.scrollTo(index * pageWidth(), 0);
    }
  }

  // The last column of vertical pages ends where its text ends, which leaves the document short of a whole page and so
  // lets the browser stop the last page a little too high. An invisible mark at the end of the last page makes it whole
  function padPages() {
    var old = document.getElementById('kr-pad');
    if (old && old.parentNode) {
      old.parentNode.removeChild(old);
    }
    if (!(paged && vertical)) {
      return;
    }
    var pad = document.createElement('div');
    pad.id = 'kr-pad';
    pad.setAttribute(
      'style',
      'position:absolute;left:0;width:1px;height:1px;visibility:hidden;top:' + (pageCount() * pageWidth() - 1) + 'px'
    );
    document.body.appendChild(pad);
  }

  // Where a box begins and ends along the way the pages are laid out
  function rectStart(rect) {
    return vertical ? rect.top : rect.left;
  }

  function rectEnd(rect) {
    return vertical ? rect.bottom : rect.right;
  }

  function lastRect(element) {
    var rects = element.getClientRects();
    return rects.length ? rects[rects.length - 1] : null;
  }

  function firstRect(element) {
    var rects = element.getClientRects();
    return rects.length ? rects[0] : null;
  }

  // Where on the screen the character at this offset of the block begins along the pages, or null if it cannot be told
  function charLeft(element, offset) {
    if (offset <= 0) {
      var first = firstRect(element);
      return first ? rectStart(first) : null;
    }
    var walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT, null);
    var remaining = offset;
    var node = walker.nextNode();
    while (node) {
      var length = node.data.length;
      if (remaining < length) {
        var range = document.createRange();
        range.setStart(node, remaining);
        range.setEnd(node, remaining + 1);
        var rects = range.getClientRects();
        if (!rects.length && remaining + 1 < length) {
          // A collapsed space has no box; the next letter is as good
          range.setStart(node, remaining + 1);
          range.setEnd(node, remaining + 2);
          rects = range.getClientRects();
        }
        return rects.length ? rectStart(rects[0]) : null;
      }
      remaining -= length;
      node = walker.nextNode();
    }
    var end = lastRect(element);
    return end ? rectStart(end) : null;
  }

  // The offset of the first character at the top left of the screen, if it is inside this block
  function caretOffset(element) {
    if (!document.caretRangeFromPoint) {
      return -1;
    }
    var style = window.getComputedStyle(document.body);
    // The first character of a page: at the top left, or for vertical text at the top right
    var x = vertical ? viewWidth() - (parseFloat(style.paddingRight) || 0) - 2 : (parseFloat(style.paddingLeft) || 0) + 2;
    var y = (parseFloat(style.paddingTop) || 0) + 4;
    var range = document.caretRangeFromPoint(x, y);
    if (!range || !element.contains(range.startContainer)) {
      return -1;
    }
    var before = document.createRange();
    before.selectNodeContents(element);
    before.setEnd(range.startContainer, range.startOffset);
    return before.toString().length;
  }

  // The first block that has anything on this page or later, and where in it the page begins
  function locatePaged() {
    var found = blocks.length - 1;
    for (var i = 0; i < blocks.length; i++) {
      var rect = lastRect(blocks[i]);
      if (rect && rectEnd(rect) > 1) {
        found = i;
        break;
      }
    }
    var element = blocks[found];
    var offset = 0;
    var rects = element.getClientRects();
    if (rects.length && rectStart(rects[0]) < -1) {
      offset = caretOffset(element);
      if (offset < 0) {
        // No caret to ask: the page is the nth part of the block, so the offset is that part of its text
        var part = 0;
        for (var j = 0; j < rects.length; j++) {
          if (rectEnd(rects[j]) > 1) {
            part = j;
            break;
          }
        }
        offset = Math.round(part / rects.length * textLength(element));
      }
    }
    return { block: found, offset: offset, atEnd: currentPage() >= pageCount() - 1 };
  }

  function restorePaged(block, offset) {
    if (block >= blocks.length) {
      block = blocks.length - 1;
      offset = 0;
    }
    if (block <= 0 && offset <= 0) {
      showPage(0);
      return;
    }
    var left = charLeft(blocks[block], offset);
    if (left === null) {
      var rect = firstRect(blocks[block]);
      left = rect ? rectStart(rect) : 0;
    }
    showPage(Math.floor((left + pageScroll()) / pageWidth()));
  }

  function turn(direction) {
    var index = currentPage() + direction;
    if (index < 0) {
      if (hasPrev) {
        window.KRBridge.prevAtEnd();
      }
      return;
    }
    if (index >= pageCount()) {
      if (hasNext) {
        window.KRBridge.next();
      }
      return;
    }
    showPage(index);
  }

  // ---- position ----------------------------------------------------------------------------------------------

  // Vertical text in the scrolling layout: the block at the right edge of the screen is the last one that starts at or
  // beyond it, as the book goes on towards the left
  function locateVertical() {
    var edge = viewWidth();
    var lo = 0;
    var hi = blocks.length - 1;
    var found = 0;
    while (lo <= hi) {
      var mid = (lo + hi) >> 1;
      if (blocks[mid].getBoundingClientRect().right >= edge - 1) {
        found = mid;
        lo = mid + 1;
      } else {
        hi = mid - 1;
      }
    }
    var rect = blocks[found].getBoundingClientRect();
    var fraction = rect.width > 0 ? Math.min(Math.max((rect.right - edge) / rect.width, 0), 1) : 0;
    return { block: found, offset: Math.round(fraction * textLength(blocks[found])), atEnd: atEnd() };
  }

  // The block at the top of the screen is the last one that starts at or above the top edge
  function locate() {
    if (vertical) {
      return locateVertical();
    }
    var lo = 0;
    var hi = blocks.length - 1;
    var found = 0;
    while (lo <= hi) {
      var mid = (lo + hi) >> 1;
      if (blocks[mid].getBoundingClientRect().top <= 1) {
        found = mid;
        lo = mid + 1;
      } else {
        hi = mid - 1;
      }
    }
    var rect = blocks[found].getBoundingClientRect();
    var fraction = rect.height > 0 ? Math.min(Math.max(-rect.top / rect.height, 0), 1) : 0;
    return { block: found, offset: Math.round(fraction * textLength(blocks[found])), atEnd: atEnd() };
  }

  function locateNow() {
    return paged ? locatePaged() : locate();
  }

  function report() {
    timer = 0;
    lastSent = Date.now();
    if (!blocks.length) {
      return;
    }
    if (speakingBlock >= 0) {
      // While the book is read aloud the place is the sentence being said, wherever the reader has scrolled to
      lastPosition = { block: speakingBlock, offset: 0 };
      window.KRBridge.report(speakingBlock, 0, false);
      return;
    }
    var position = locateNow();
    lastPosition = { block: position.block, offset: position.offset };
    window.KRBridge.report(position.block, position.offset, position.atEnd);
  }

  function schedule() {
    if (!started || timer) {
      return;
    }
    timer = setTimeout(report, Math.max(0, 300 - (Date.now() - lastSent)));
  }

  function restore(block, offset) {
    if (!blocks.length) {
      return;
    }
    if (paged) {
      restorePaged(block, offset);
      return;
    }
    if (block <= 0 && offset <= 0) {
      if (vsWrap) {
        vsWrap.scrollLeft = 0;
      }
      window.scrollTo(0, 0);
      return;
    }
    // A book edited since the position was saved may have fewer blocks; the last one is the best guess then
    if (block >= blocks.length) {
      block = blocks.length - 1;
      offset = 0;
    }
    var element = blocks[block];
    var length = textLength(element);
    var fraction = length > 0 ? Math.min(offset / length, 1) : 0;
    if (vertical) {
      var rect = element.getBoundingClientRect();
      // The place is to be at the right edge; the part of the block before it has gone past that edge
      scrollXTo(scrollXNow() + rect.right - fraction * rect.width - viewWidth(), false);
      return;
    }
    element.scrollIntoView({ block: 'start' });
    if (fraction > 0) {
      var rect = element.getBoundingClientRect();
      window.scrollTo(0, window.pageYOffset + rect.top + fraction * rect.height);
    }
  }

  function applyCss(css) {
    var style = document.getElementById('kr-user');
    if (style && style.textContent !== css) {
      style.textContent = css;
    }
  }

  // Whether the book's own style asks for vertical lines: the page itself, its body or its first block say so, or a
  // style sheet of the page in the old prefixed forms. Looked at before the reader's style is applied
  function isVerticalMode(value) {
    return !!value && (value.indexOf('vertical') === 0 || value === 'tb-rl');
  }

  function cssAsksVertical() {
    var places = [document.documentElement, document.body, blocks.length ? blocks[0] : null];
    for (var i = 0; i < places.length; i++) {
      if (places[i] && isVerticalMode(window.getComputedStyle(places[i]).writingMode)) {
        return true;
      }
    }
    var styles = document.querySelectorAll('style');
    for (var j = 0; j < styles.length; j++) {
      var id = styles[j].id;
      if (id === 'kr-user' || id === 'kr-base' || id === 'kr-marks') {
        continue;
      }
      var text = (styles[j].textContent || '').toLowerCase().split(' ').join('');
      if (text.indexOf('-epub-writing-mode:vertical') >= 0 || text.indexOf('-webkit-writing-mode:vertical') >= 0) {
        return true;
      }
    }
    return false;
  }

  // Marks the document as vertical or as forced horizontal, which the reader's style sheet is written against
  function applyDirection() {
    vertical = dirMode === 'vertical' || (dirMode !== 'horizontal' && (bookHint || bookCssVertical));
    var root = document.documentElement;
    root.classList.toggle('kr-v', vertical);
    root.classList.toggle('kr-h', dirMode === 'horizontal');
  }

  function goTo(id) {
    var name = id;
    try {
      name = decodeURIComponent(id);
    } catch (e) {
      name = id;
    }
    var element = document.getElementById(name) || document.getElementsByName(name)[0];
    if (element) {
      element.scrollIntoView();
      if (paged) {
        // The browser may stop between two columns; a page is a whole column
        showPage(Math.round(pageScroll() / pageWidth()));
      }
      return true;
    }
    return false;
  }

  function goToEnd() {
    if (paged) {
      showPage(pageCount() - 1);
    } else if (vertical) {
      scrollXTo(-(vsWrap || scroller()).scrollWidth, false);
    } else {
      window.scrollTo(0, scroller().scrollHeight);
    }
  }

  function navBar(label, handler) {
    var bar = document.createElement('div');
    bar.className = 'kr-nav';
    var button = document.createElement('button');
    button.type = 'button';
    button.textContent = label;
    button.addEventListener('click', handler);
    bar.appendChild(button);
    return bar;
  }

  function buildNav(config) {
    if (config.hasPrev) {
      document.body.insertBefore(navBar(config.prevLabel, function () { window.KRBridge.prev(); }), document.body.firstChild);
    }
    if (config.hasNext) {
      document.body.appendChild(navBar(config.nextLabel, function () { window.KRBridge.next(); }));
    }
  }

  function markTouched() {
    touched = true;
  }

  // The page's base address is its own entry, so a link to "#note" would otherwise be left to the app to untangle
  function onClick(event) {
    var node = event.target;
    var link = null;
    while (node && node !== document.body) {
      if (node.tagName === 'A' && node.hasAttribute('href')) {
        link = node;
        break;
      }
      if (node.tagName === 'BUTTON' || (node.className && String(node.className).indexOf('kr-nav') >= 0)) {
        return;
      }
      node = node.parentNode;
    }
    if (link) {
      var href = link.getAttribute('href');
      // Every link goes to the app, which knows whether it leads to a footnote, another chapter or the web
      if (href) {
        event.preventDefault();
        window.KRBridge.link(JSON.stringify(linkFacts(link)));
      }
      return;
    }
    var tapped = event.target && event.target.closest ? event.target.closest('mark.kr-hl') : null;
    if (tapped) {
      window.KRBridge.highlightTapped(tapped.getAttribute('data-kr-h') || '');
      return;
    }
    var fraction = event.clientX / viewWidth();
    // Vertical text is turned from the right: the left side is the way forward
    if (paged && fraction < 1 / 3) {
      turn(vertical ? 1 : -1);
    } else if (paged && fraction > 2 / 3) {
      turn(vertical ? -1 : 1);
    } else {
      window.KRBridge.tap(fraction);
    }
  }

  function onTouchStart(event) {
    markTouched();
    auto.touching = true;
    if (event.touches.length === 1) {
      swipe = { x: event.touches[0].clientX, y: event.touches[0].clientY };
    } else {
      swipe = null;
    }
  }

  function onTouchEnd(event) {
    if (auto.touching && event.touches.length === 0) {
      auto.touching = false;
      auto.resumeAt = performance.now() + 2000;
    }
    if (!swipe || !paged || event.changedTouches.length === 0) {
      swipe = null;
      return;
    }
    var dx = event.changedTouches[0].clientX - swipe.x;
    var dy = event.changedTouches[0].clientY - swipe.y;
    swipe = null;
    if (Math.abs(dx) > 48 && Math.abs(dx) > Math.abs(dy) * 1.5) {
      // The finger goes the way the page does: to the left for a book that is turned from the right to the left, and
      // to the right for vertical text, whose pages come from the left
      var forward = vertical ? dx > 0 : dx < 0;
      turn(forward ? 1 : -1);
    }
  }

  function onTouchCancel() {
    swipe = null;
    auto.touching = false;
    auto.resumeAt = performance.now() + 2000;
  }

  // A new size (a turned phone) makes new pages; the reader goes back to the text they were on
  function onResize() {
    if (!started || !paged) {
      return;
    }
    clearTimeout(resizeTimer);
    resizeTimer = setTimeout(function () {
      padPages();
      restore(lastPosition.block, lastPosition.offset);
    }, 150);
  }

  // ---- autoscroll --------------------------------------------------------------------------------------------

  function stopAuto(notify) {
    if (auto.raf) {
      cancelAnimationFrame(auto.raf);
    }
    auto.raf = 0;
    var wasOn = auto.on;
    auto.on = false;
    if (wasOn && notify) {
      window.KRBridge.autoscrollEnded();
    }
  }

  // One step a display frame; the fraction of a pixel that does not fit is carried to the next frame
  function tick(now) {
    if (!auto.on) {
      return;
    }
    auto.raf = requestAnimationFrame(tick);
    var elapsed = Math.min(Math.max(now - auto.last, 0), 50);
    auto.last = now;
    if (auto.touching || now < auto.resumeAt) {
      auto.ease = 0;
      return;
    }
    auto.ease = Math.min(auto.ease + elapsed, 400);
    var t = auto.ease / 400;
    var factor = t * t * (3 - 2 * t);
    auto.acc += auto.speed * factor * elapsed / 1000;
    var ratio = window.devicePixelRatio || 1;
    var whole = Math.floor(auto.acc * ratio) / ratio;
    if (whole > 0) {
      auto.acc -= whole;
      if (vertical) {
        scrollXBy(-whole, false);
      } else {
        window.scrollBy(0, whole);
      }
    }
    if (atEnd()) {
      stopAuto(true);
    }
  }

  function startAuto(speed) {
    if (paged || !started) {
      return false;
    }
    stopAuto(false);
    auto.on = true;
    auto.speed = speed;
    auto.acc = 0;
    auto.ease = 0;
    auto.last = performance.now();
    auto.touching = false;
    auto.resumeAt = 0;
    auto.raf = requestAnimationFrame(tick);
    return true;
  }

  // ---- reading aloud -----------------------------------------------------------------------------------------

  function follow(element) {
    if (paged) {
      var left = charLeft(element, 0);
      if (left !== null) {
        var index = Math.floor((left + pageScroll()) / pageWidth());
        if (index !== currentPage()) {
          showPage(index);
        }
      }
      return;
    }
    var rect = element.getBoundingClientRect();
    if (vertical) {
      var edge = viewWidth();
      if (rect.right > edge || rect.left < 8) {
        scrollXTo(scrollXNow() + rect.right - edge * 0.85, true);
      }
      return;
    }
    if (rect.top < 0 || rect.bottom > window.innerHeight - 8) {
      window.scrollTo({ top: window.pageYOffset + rect.top - window.innerHeight * 0.15, behavior: 'smooth' });
    }
  }

  // ---- highlights, found places, selections and notes ------------------------------------------------------

  var findTimer = 0;
  var STRUCTURE = { TABLE: 1, TBODY: 1, THEAD: 1, TFOOT: 1, TR: 1, UL: 1, OL: 1, DL: 1 };
  var INLINE = { A: 1, SPAN: 1, SUP: 1, SUB: 1, I: 1, B: 1, EM: 1, STRONG: 1, SMALL: 1, ABBR: 1 };
  var NOTE_BLOCKS = {
    P: 1, DIV: 1, LI: 1, DD: 1, DT: 1, BLOCKQUOTE: 1, ASIDE: 1, SECTION: 1, ARTICLE: 1,
    H1: 1, H2: 1, H3: 1, H4: 1, H5: 1, H6: 1
  };

  function addStyles() {
    var style = document.createElement('style');
    style.id = 'kr-marks';
    // See-through colours, and the text keeps its own: they read on the light, dark and sepia themes alike. The
    // reader's theme clears every background in the body with an important rule, so these have to be important too,
    // and more specific than it, to show at all
    style.textContent =
      'body mark.kr-hl,body mark.kr-find{color:inherit;border-radius:2px}' +
      'body mark.kr-c0{background-color:rgba(255,214,0,0.34) !important}' +
      'body mark.kr-c1{background-color:rgba(76,200,90,0.34) !important}' +
      'body mark.kr-c2{background-color:rgba(66,165,245,0.34) !important}' +
      'body mark.kr-c3{background-color:rgba(240,98,146,0.34) !important}' +
      'body mark.kr-note{text-decoration:underline dotted}' +
      'body mark.kr-find{background-color:rgba(255,140,0,0.55) !important;outline:2px solid rgba(255,140,0,0.9)}';
    document.head.appendChild(style);
  }

  // Text that is part of the book: what the block's textContent holds, less the script and the chapter buttons that
  // the reader put into the page itself (they only matter when the whole body is the one block)
  function counts(node) {
    var parent = node.parentNode;
    if (!parent || parent.tagName === 'SCRIPT') {
      return false;
    }
    return !(parent.closest && parent.closest('.kr-nav'));
  }

  function textNodesOf(block) {
    var out = [];
    var walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT, null);
    var node = walker.nextNode();
    while (node) {
      if (counts(node)) {
        out.push(node);
      }
      node = walker.nextNode();
    }
    return out;
  }

  function blockText(block) {
    return textNodesOf(block).map(function (node) { return node.data; }).join('');
  }

  // Puts each stretch of text between the two places in a mark of its own. Only text nodes are split and wrapped, so
  // the blocks and the characters that positions are counted in stay exactly as they were
  function wrapRange(sb, so, eb, eo, className, id) {
    var made = [];
    var last = Math.min(eb, blocks.length - 1);
    for (var b = Math.max(sb, 0); b <= last; b++) {
      var nodes = textNodesOf(blocks[b]);
      var from = b === sb ? so : 0;
      var to = b === eb ? eo : Infinity;
      var position = 0;
      for (var i = 0; i < nodes.length; i++) {
        var node = nodes[i];
        var length = node.data.length;
        var start = Math.max(from, position) - position;
        var end = Math.min(to, position + length) - position;
        position += length;
        if (end <= start) {
          continue;
        }
        // Blanks between the rows of a table or the items of a list are no text; a mark there would upset the layout
        if (STRUCTURE[node.parentNode.tagName] && !node.data.trim()) {
          continue;
        }
        var middle = node;
        if (start > 0) {
          middle = node.splitText(start);
        }
        if (end - start < middle.data.length) {
          middle.splitText(end - start);
        }
        var mark = document.createElement('mark');
        mark.className = className;
        if (id) {
          mark.setAttribute('data-kr-h', id);
        }
        middle.parentNode.insertBefore(mark, middle);
        mark.appendChild(middle);
        made.push(mark);
      }
    }
    return made;
  }

  function unwrapAll(selector) {
    var marks = document.querySelectorAll(selector);
    var parents = [];
    for (var i = 0; i < marks.length; i++) {
      var mark = marks[i];
      var parent = mark.parentNode;
      if (!parent) {
        continue;
      }
      while (mark.firstChild) {
        parent.insertBefore(mark.firstChild, mark);
      }
      parent.removeChild(mark);
      if (parents.indexOf(parent) < 0) {
        parents.push(parent);
      }
    }
    // The pieces of text the marks split are put back together
    parents.forEach(function (parent) { parent.normalize(); });
  }

  function setHighlights(list) {
    unwrapAll('mark.kr-hl');
    if (!list) {
      return;
    }
    // Oldest first, so that a newer highlight over an older one sits inside it and is the one a tap finds
    list.forEach(function (item) {
      var color = item.c >= 0 && item.c < 4 ? item.c : 0;
      wrapRange(item.sb, item.so, item.eb, item.eo, 'kr-hl kr-c' + color + (item.n ? ' kr-note' : ''), String(item.id));
    });
  }

  function clearFind() {
    clearTimeout(findTimer);
    findTimer = 0;
    unwrapAll('mark.kr-find');
  }

  // Marks a place for a moment and brings it to the screen
  function showMatch(sb, so, eb, eo) {
    clearFind();
    if (sb < 0 || sb >= blocks.length) {
      return false;
    }
    var made = wrapRange(sb, so, eb, eo, 'kr-find', '');
    if (!made.length) {
      return false;
    }
    if (paged) {
      var rects = made[0].getClientRects();
      var rect = rects.length ? rects[0] : made[0].getBoundingClientRect();
      showPage(Math.floor((rectStart(rect) + pageScroll()) / pageWidth()));
    } else if (vertical) {
      var vRects = made[0].getClientRects();
      var vRect = vRects.length ? vRects[0] : made[0].getBoundingClientRect();
      scrollXTo(scrollXNow() + vRect.right - viewWidth() * 0.7, false);
    } else {
      made[0].scrollIntoView({ block: 'center' });
    }
    target = { block: sb, offset: so };
    findTimer = setTimeout(clearFind, 3000);
    return true;
  }

  function squash(text) {
    var out = '';
    var space = true;
    for (var i = 0; i < text.length; i++) {
      var code = text.charCodeAt(i);
      if (code <= 32 || code === 160) {
        if (!space) {
          out += ' ';
          space = true;
        }
      } else {
        out += text.charAt(i);
        space = false;
      }
    }
    return out.trim();
  }

  // The character of the block that a point of the selection is at
  function offsetIn(block, node, offset) {
    var nodes = textNodesOf(block);
    var total = 0;
    if (node.nodeType === 3) {
      for (var i = 0; i < nodes.length; i++) {
        if (nodes[i] === node) {
          return total + offset;
        }
        total += nodes[i].data.length;
      }
      return total;
    }
    var point = document.createRange();
    point.setStart(node, offset);
    point.collapse(true);
    for (var j = 0; j < nodes.length; j++) {
      if (point.comparePoint(nodes[j], nodes[j].data.length) !== -1) {
        break;
      }
      total += nodes[j].data.length;
    }
    return total;
  }

  // A point of the selection as a block and a character in it; one outside every block is moved to the nearest block
  function pointToBlock(node, offset, isStart) {
    var element = node.nodeType === 1 ? node : node.parentNode;
    var block = element && element.closest ? element.closest('[data-kr-b]') : null;
    if (block) {
      var index = blocks.indexOf(block);
      if (index >= 0) {
        return { block: index, offset: offsetIn(block, node, offset) };
      }
    }
    var point = document.createRange();
    point.setStart(node, offset);
    point.collapse(true);
    if (isStart) {
      for (var i = 0; i < blocks.length; i++) {
        if (point.comparePoint(blocks[i], 0) === 1) {
          return { block: i, offset: 0 };
        }
      }
      return null;
    }
    for (var j = blocks.length - 1; j >= 0; j--) {
      if (point.comparePoint(blocks[j], blocks[j].childNodes.length) === -1) {
        return { block: j, offset: blockText(blocks[j]).length };
      }
    }
    return null;
  }

  function quoteOf(a, b) {
    var parts = [];
    for (var i = a.block; i <= b.block; i++) {
      var text = blockText(blocks[i]);
      parts.push(text.substring(i === a.block ? a.offset : 0, i === b.block ? b.offset : text.length));
    }
    return squash(parts.join(' ')).substring(0, 1000);
  }

  function selectionData() {
    var selection = window.getSelection();
    if (!selection || selection.rangeCount === 0 || selection.isCollapsed) {
      return null;
    }
    var range = selection.getRangeAt(0);
    var a = pointToBlock(range.startContainer, range.startOffset, true);
    var b = pointToBlock(range.endContainer, range.endOffset, false);
    if (!a || !b || a.block > b.block || (a.block === b.block && a.offset >= b.offset)) {
      return null;
    }
    var quote = quoteOf(a, b);
    if (!quote) {
      return null;
    }
    return { sb: a.block, so: a.offset, eb: b.block, eo: b.offset, quote: quote };
  }

  // What a note is held by: the place a link leads to, unless that is only a tiny anchor; see Footnotes.container
  function noteHolder(element) {
    var after = element.nextElementSibling;
    if (!(element.textContent || '').trim() && after && NOTE_BLOCKS[after.tagName] && (after.textContent || '').trim()) {
      return after;
    }
    var current = element;
    while (current && current !== document.body && current !== document.documentElement) {
      var tiny = (current.textContent || '').trim().length < 3;
      if (!tiny && !INLINE[current.tagName]) {
        return current;
      }
      current = current.parentElement;
    }
    return element;
  }

  // What the app needs to tell a link to a footnote from any other link, and to show the note
  function linkFacts(link) {
    var facts = {
      href: link.href || '',
      linkType: link.getAttribute('epub:type') || '',
      linkRole: link.getAttribute('role') || ''
    };
    var attribute = link.getAttribute('href') || '';
    if (attribute.charAt(0) === '#' && attribute.length > 1) {
      var name = attribute.substring(1);
      try {
        name = decodeURIComponent(name);
      } catch (e) {
        name = attribute.substring(1);
      }
      var element = document.getElementById(name) || document.getElementsByName(name)[0];
      if (element) {
        var holder = noteHolder(element);
        facts.target = {
          type: element.getAttribute('epub:type') || holder.getAttribute('epub:type') || '',
          role: element.getAttribute('role') || holder.getAttribute('role') || '',
          id: element.id || holder.id || '',
          cls: (String(element.className || '') + ' ' + String(holder.className || '')).trim(),
          len: (holder.textContent || '').trim().length,
          html: (holder.outerHTML || '').substring(0, 40000)
        };
      }
    }
    return facts;
  }

  window.KR = {
    init: function (config) {
      if (started) {
        return;
      }
      paged = config.paged === true;
      hasPrev = config.hasPrev === true;
      hasNext = config.hasNext === true;
      dirMode = config.direction || 'auto';
      bookHint = config.bookVertical === true;
      // Looked at whatever the setting is, so that choosing Auto later knows it; nothing of the reader's is applied yet
      bookCssVertical = cssAsksVertical();
      applyDirection();
      applyCss(config.css);
      padPages();
      addStyles();
      buildNav(config);
      // After the chapter buttons are in the body, so that they scroll with the text
      syncWrapper();
      if (config.highlights) {
        setHighlights(config.highlights);
      }
      if (config.anchor) {
        goTo(config.anchor);
      } else if (config.toEnd) {
        goToEnd();
      } else {
        target = { block: config.block, offset: config.offset };
        restore(config.block, config.offset);
      }
      if (config.mark) {
        showMatch(config.mark.sb, config.mark.so, config.mark.eb, config.mark.eo);
      }
      reveal();
      ['touchstart', 'wheel', 'mousedown', 'keydown'].forEach(function (name) {
        window.addEventListener(name, markTouched, { passive: true });
      });
      window.addEventListener('touchstart', onTouchStart, { passive: true });
      window.addEventListener('touchend', onTouchEnd, { passive: true });
      window.addEventListener('touchcancel', onTouchCancel, { passive: true });
      window.addEventListener('resize', onResize);
      // Pictures that arrive late push the text down, so put the reader back until the user takes over
      Array.prototype.forEach.call(document.images, function (image) {
        if (!image.complete) {
          image.addEventListener('load', function () {
            if (!touched && target) {
              padPages();
              restore(target.block, target.offset);
            }
          });
        }
      });
      window.addEventListener('scroll', schedule, { passive: true });
      document.addEventListener('click', onClick);
      started = true;
      setTimeout(report, 50);
    },
    // New settings change the layout, so the text that was at the top is put back there
    setCss: function (css, newPaged, direction) {
      var wantPaged = newPaged === true;
      if (!started || !blocks.length) {
        dirMode = direction || dirMode;
        applyDirection();
        applyCss(css);
        paged = wantPaged;
        syncWrapper();
        padPages();
        return;
      }
      var position = locateNow();
      var wasVertical = vertical;
      dirMode = direction || dirMode;
      applyDirection();
      applyCss(css);
      if (wantPaged !== paged || vertical !== wasVertical) {
        stopAuto(true);
      }
      paged = wantPaged;
      syncWrapper();
      padPages();
      restore(position.block, position.offset);
      target = { block: position.block, offset: position.offset };
      schedule();
    },
    goTo: goTo,
    setHighlights: setHighlights,
    // A place of the text, from a block and a character in it to another, shown for a moment
    showMatch: showMatch,
    // The selected text as blocks and characters, or null when nothing usable is selected
    selection: selectionData,
    clearSelection: function () {
      var selection = window.getSelection();
      if (selection) {
        selection.removeAllRanges();
      }
    },
    page: function (direction) {
      if (paged) {
        turn(direction);
      } else if (vertical) {
        scrollXBy(-direction * viewWidth() * 0.9, true);
      } else {
        window.scrollBy({ top: direction * window.innerHeight * 0.9, behavior: 'smooth' });
      }
    },
    // Autoscroll: speed is in CSS pixels (dp) a second
    autoscroll: function (on, speed) {
      if (on) {
        return startAuto(speed);
      }
      stopAuto(false);
      return true;
    },
    setAutoscrollSpeed: function (speed) {
      auto.speed = speed;
    },
    // What the speech engine needs: the language of the book and the text of every block
    speechData: function () {
      var root = document.documentElement;
      return {
        lang: root.getAttribute('lang') || root.getAttribute('xml:lang') || '',
        texts: blocks.map(function (block) { return block.textContent || ''; })
      };
    },
    topBlock: function () {
      return blocks.length ? locateNow().block : 0;
    },
    // Marks the block being read and brings it to the screen; -1 clears the mark
    speak: function (block) {
      var previous = document.querySelector('.kr-speaking');
      if (previous) {
        previous.classList.remove('kr-speaking');
      }
      speakingBlock = block >= 0 && block < blocks.length ? block : -1;
      if (speakingBlock >= 0) {
        var element = blocks[speakingBlock];
        element.classList.add('kr-speaking');
        follow(element);
      }
      clearTimeout(timer);
      timer = 0;
      report();
    }
  };
  if (window.KRBridge && window.KRBridge.ready) {
    window.KRBridge.ready();
  }
})();
"""
}
