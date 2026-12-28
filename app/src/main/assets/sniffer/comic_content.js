(() => {
  if (window !== window.top) return;
  if (window.__noDownloadComicInjected) return;
  window.__noDownloadComicInjected = true;

  const PORT_NAME = "comic_tab";
  const LAZY_ATTRS = [
    "data-original",
    "data-src",
    "data-lazy-src",
    "data-url",
    "data-echo",
    "data-actualsrc",
    "data-img",
    "data-origin",
    "data-ks-lazyload",
    "data-cfsrc"
  ];
  const PLACEHOLDER_RE = /(blank|spacer|loading|placeholder|transparent|pixel|1x1|grey|gray|default_cover)\.(gif|png|jpg|svg)/i;
  const SVG_URL_RE = /\.svg(?:$|[?#])/i;
  const AD_HINT_RE = /(ad[-_]?banner|advert|sponsor|logo|avatar|icon|emoji|badge|favicon|gravatar|qrcode|qr[-_]?code)/i;

  let port = null;
  let reconnectAttempts = 0;
  let activeCaptureId = null;
  let captureCancelled = false;
  const pendingAcks = new Map();

  function scheduleReconnect() {
    if (port || reconnectAttempts >= 6) return;
    const delayMs = 350 * (reconnectAttempts + 1);
    reconnectAttempts++;
    setTimeout(() => {
      if (!port) connectPort();
    }, delayMs);
  }

  function connectPort() {
    if (port) return port;
    try {
      port = browser.runtime.connect({ name: PORT_NAME });
      reconnectAttempts = 0;
      port.onMessage.addListener((msg) => {
        if (!msg || typeof msg !== "object") return;
        handleNativeCommand(msg);
      });
      port.onDisconnect.addListener(() => {
        port = null;
        rejectAllAcks();
        scheduleReconnect();
      });
      port.postMessage({ event: "hello", pageUrl: location.href });
    } catch (e) {
      port = null;
      scheduleReconnect();
    }
    return port;
  }

  function postNative(payload) {
    const p = connectPort();
    if (!p) return false;
    try {
      p.postMessage(payload);
      return true;
    } catch (e) {
      port = null;
      return false;
    }
  }

  function rejectAllAcks() {
    for (const [, resolver] of pendingAcks) {
      try {
        resolver();
      } catch (e) {}
    }
    pendingAcks.clear();
  }

  function waitForAck(captureId, pageIndex, timeoutMs = 10000) {
    return new Promise((resolve) => {
      const key = `${captureId}:${pageIndex}`;
      const timer = setTimeout(() => {
        pendingAcks.delete(key);
        resolve();
      }, timeoutMs);
      pendingAcks.set(key, () => {
        clearTimeout(timer);
        pendingAcks.delete(key);
        resolve();
      });
    });
  }

  function resolveUrl(raw) {
    if (!raw) return "";
    const trimmed = String(raw).trim();
    if (!trimmed || trimmed.startsWith("data:image/svg") || trimmed.startsWith("javascript:")) {
      return "";
    }
    try {
      const u = new URL(trimmed, location.href);
      if (u.protocol !== "http:" && u.protocol !== "https:") return "";
      return u.href;
    } catch (e) {
      return "";
    }
  }

  function pickLargestSrcset(srcset) {
    if (!srcset) return "";
    const parts = srcset.split(",").map((s) => s.trim()).filter(Boolean);
    let bestUrl = "";
    let bestScore = -1;
    for (const part of parts) {
      const tokens = part.split(/\s+/);
      const url = resolveUrl(tokens[0]);
      if (!url) continue;
      let score = 0;
      if (tokens[1]) {
        const m = tokens[1].match(/^(\d+(?:\.\d+)?)(w|x)$/i);
        if (m) {
          score = parseFloat(m[1]) * (m[2].toLowerCase() === "x" ? 1000 : 1);
        }
      }
      if (score >= bestScore) {
        bestScore = score;
        bestUrl = url;
      }
    }
    return bestUrl;
  }

  function extractImgUrl(img) {
    for (const attr of LAZY_ATTRS) {
      const val = img.getAttribute(attr);
      const resolved = resolveUrl(val);
      if (resolved && !PLACEHOLDER_RE.test(resolved) && !SVG_URL_RE.test(resolved)) return resolved;
    }
    const srcsetUrl = pickLargestSrcset(img.getAttribute("data-srcset") || img.getAttribute("srcset"));
    if (srcsetUrl && !PLACEHOLDER_RE.test(srcsetUrl) && !SVG_URL_RE.test(srcsetUrl)) return srcsetUrl;

    const current = resolveUrl(img.currentSrc || img.getAttribute("src") || img.src);
    if (current && !PLACEHOLDER_RE.test(current) && !SVG_URL_RE.test(current)) return current;
    return "";
  }

  function isInsideChromeContainer(el) {
    let cur = el.parentElement;
    let depth = 0;
    while (cur && depth < 6) {
      const tag = (cur.tagName || "").toLowerCase();
      if (tag === "header" || tag === "nav" || tag === "footer" || tag === "aside") {
        return true;
      }
      const clsId = `${cur.className || ""} ${cur.id || ""}`.toLowerCase();
      if (/(navbar|sidebar|footer|header-bar|comment|recommend|related|advert|ad-slot|banner-ad)/.test(clsId)) {
        return true;
      }
      cur = cur.parentElement;
      depth++;
    }
    return false;
  }

  function isLikelyAdOrIcon(img, url, rect) {
    const w = img.naturalWidth || Math.round(rect.width) || parseInt(img.getAttribute("width") || "0", 10) || 0;
    const h = img.naturalHeight || Math.round(rect.height) || parseInt(img.getAttribute("height") || "0", 10) || 0;
    const clsId = `${img.className || ""} ${img.id || ""} ${img.alt || ""}`.toLowerCase();

    if (w > 0 && h > 0) {
      if (w < 240 && h < 240) return true;
      if (h < 120 && w / Math.max(h, 1) > 4.0) return true; // thin ad strip
    }
    if (isInsideChromeContainer(img) && w < 460 && h < 460) {
      return true;
    }
    if (AD_HINT_RE.test(clsId) && w < 460 && h < 460) {
      return true;
    }
    if (AD_HINT_RE.test(url) && w < 460 && h < 460) {
      return true;
    }
    return false;
  }

  function getElementDimensions(el) {
    const rect = el.getBoundingClientRect();
    const w = el.naturalWidth || el.width || Math.round(rect.width) || 0;
    const h = el.naturalHeight || el.height || Math.round(rect.height) || 0;
    return { width: w, height: h, rect };
  }

  function detectTitle() {
    const candidates = [
      document.querySelector("#gn"),
      document.querySelector("#gj"),
      document.querySelector(".panel-heading h1"),
      document.querySelector("h1.title"),
      document.querySelector("h1")
    ];
    for (const el of candidates) {
      const txt = el && el.textContent ? el.textContent.trim() : "";
      if (txt && txt.length >= 2 && txt.length <= 180) {
        return txt;
      }
    }
    return (document.title || "未命名漫画").trim();
  }

  function scanWebtoonImages() {
    const imgs = Array.from(document.querySelectorAll("img"));
    const seen = new Set();
    const results = [];
    for (const img of imgs) {
      const url = extractImgUrl(img);
      if (!url || seen.has(url)) continue;
      const { width, height, rect } = getElementDimensions(img);
      if (isLikelyAdOrIcon(img, url, rect)) continue;
      seen.add(url);
      results.push({
        index: results.length,
        url,
        width,
        height
      });
    }
    return results;
  }

  function collectCanvasPanels() {
    const panels = [];
    const seenEls = new Set();

    // Support JM-style scramble containers and direct canvas/comic panel lists
    const scrambleContainers = Array.from(
      document.querySelectorAll(".scramble-page, [id^='album_photo_'], .comic-page, .manga-page, .chapter-page")
    );
    if (scrambleContainers.length >= 2) {
      for (const box of scrambleContainers) {
        const canvas = box.querySelector("canvas");
        const img = box.querySelector("img");
        if (canvas || img) {
          panels.push({ container: box, canvas: canvas || null, img: img || null });
          if (canvas) seenEls.add(canvas);
          if (img) seenEls.add(img);
        }
      }
    }

    const allCanvases = Array.from(document.querySelectorAll("canvas"));
    for (const c of allCanvases) {
      if (seenEls.has(c)) continue;
      const rect = c.getBoundingClientRect();
      const w = c.width || Math.round(rect.width);
      const h = c.height || Math.round(rect.height);
      if (w >= 240 || h >= 240) {
        seenEls.add(c);
        panels.push({ container: c.parentElement || c, canvas: c, img: null });
      }
    }
    return panels;
  }

  function scanGalleryIndex() {
    // 1. E-Hentai / ExHentai style gallery index (#gdt a[href*="/s/"])
    const ehLinks = Array.from(document.querySelectorAll('#gdt a[href*="/s/"]'));
    if (ehLinks.length >= 1) {
      const viewerUrls = [];
      const seen = new Set();
      for (const a of ehLinks) {
        const href = resolveUrl(a.getAttribute("href"));
        if (href && !seen.has(href)) {
          seen.add(href);
          viewerUrls.push(href);
        }
      }
      const paginationUrls = [];
      const seenPages = new Set([location.href]);
      for (const a of document.querySelectorAll(".ptt a[href], .ptb a[href]")) {
        const href = resolveUrl(a.getAttribute("href"));
        if (href && !seenPages.has(href) && /[?&]p=\d+/.test(href)) {
          seenPages.add(href);
          paginationUrls.push(href);
        }
      }
      let totalPagesHint = null;
      const gddText = (document.querySelector("#gdd") || document.body).textContent || "";
      const pageMatch = gddText.match(/(\d+)\s*pages/i);
      if (pageMatch) {
        totalPagesHint = parseInt(pageMatch[1], 10);
      }
      let coverUrl = null;
      const gd1 = document.querySelector("#gd1 img");
      if (gd1) {
        coverUrl = extractImgUrl(gd1) || null;
      } else {
        const gd1Div = document.querySelector("#gd1 div");
        const bg = gd1Div ? (gd1Div.style.backgroundImage || getComputedStyle(gd1Div).backgroundImage) : "";
        const m = bg && bg.match(/url\(["']?([^"')]+)["']?\)/i);
        if (m) coverUrl = resolveUrl(m[1]) || null;
      }
      return {
        viewerUrls,
        paginationUrls,
        totalPagesHint: totalPagesHint || viewerUrls.length,
        coverUrl
      };
    }

    // 2. Generic thumbnail gallery (e.g., nhentai .thumb-container a, or repeated viewer links wrapping thumbnails)
    const thumbAnchors = Array.from(
      document.querySelectorAll(".thumb-container a[href], .gallery-thumbs a[href], .gallery a[href], a[href]")
    );
    const groups = new Map();
    for (const a of thumbAnchors) {
      const href = resolveUrl(a.getAttribute("href"));
      if (!href || href === location.href) continue;
      const img = a.querySelector("img");
      if (!img) continue;
      if (isInsideChromeContainer(a)) continue;
      try {
        const u = new URL(href);
        if (u.origin !== location.origin) continue;
        const segments = u.pathname.split("/").filter(Boolean);
        if (segments.length < 2) continue;
        // Group by path prefix excluding trailing numeric/hash page token
        const patternKey = `${segments.slice(0, -1).join("/")}|len:${segments.length}`;
        if (!groups.has(patternKey)) groups.set(patternKey, []);
        groups.get(patternKey).push({ href, thumbUrl: extractImgUrl(img) });
      } catch (e) {}
    }

    let bestGroup = [];
    for (const list of groups.values()) {
      const unique = [];
      const seen = new Set();
      for (const item of list) {
        if (!seen.has(item.href)) {
          seen.add(item.href);
          unique.push(item);
        }
      }
      if (unique.length > bestGroup.length) {
        bestGroup = unique;
      }
    }

    if (bestGroup.length >= 6) {
      const paginationUrls = [];
      const seenPages = new Set([location.href]);
      for (const a of document.querySelectorAll('a[rel="next"], .pagination a[href], .pager a[href], nav a[href*="page="], a[href*="?p="]')) {
        const href = resolveUrl(a.getAttribute("href"));
        if (href && !seenPages.has(href) && /[?&](p|page)=\d+/i.test(href)) {
          seenPages.add(href);
          paginationUrls.push(href);
        }
      }
      return {
        viewerUrls: bestGroup.map((x) => x.href),
        paginationUrls,
        totalPagesHint: bestGroup.length,
        coverUrl: bestGroup[0].thumbUrl || null
      };
    }

    return null;
  }

  function scanGallerySingle() {
    // 1. E-Hentai single-page viewer (#img + a#next)
    const ehImg = document.querySelector("img#img");
    const ehNext = document.querySelector("a#next");
    if (ehImg) {
      const imgUrl = extractImgUrl(ehImg);
      const nextUrl = ehNext ? resolveUrl(ehNext.getAttribute("href")) : "";
      let currentPageHint = null;
      let totalPagesHint = null;
      const sn = document.querySelector(".sn div, #i2 .sn");
      if (sn) {
        const m = (sn.textContent || "").match(/(\d+)\s*\/\s*(\d+)/);
        if (m) {
          currentPageHint = parseInt(m[1], 10);
          totalPagesHint = parseInt(m[2], 10);
        }
      }
      const origEl = document.querySelector('#i7 a[href*="fullimg"], a[href*="fullimg"]');
      const currentOriginalImageUrl = origEl ? (resolveUrl(origEl.getAttribute("href")) || null) : null;
      if (imgUrl) {
        return {
          currentImageUrl: imgUrl,
          nextPageUrl: nextUrl && nextUrl !== location.href ? nextUrl : null,
          currentPageHint,
          totalPagesHint,
          currentOriginalImageUrl
        };
      }
    }

    // 2. Generic single-page comic viewer: 1 dominant large image + next page link
    const largeImgs = [];
    for (const img of document.querySelectorAll("img")) {
      const url = extractImgUrl(img);
      if (!url) continue;
      const { width, height, rect } = getElementDimensions(img);
      if (Math.max(width, height) >= 380 && !isLikelyAdOrIcon(img, url, rect)) {
        largeImgs.push({ img, url, area: Math.max(width, 1) * Math.max(height, 1) });
      }
    }
    if (largeImgs.length === 1 || (largeImgs.length === 2 && largeImgs[0].area > largeImgs[1].area * 3)) {
      largeImgs.sort((a, b) => b.area - a.area);
      const hero = largeImgs[0];
      const nextCandidates = [
        document.querySelector('a#next[href]'),
        document.querySelector('a[rel="next"][href]'),
        document.querySelector('a.next[href]'),
        document.querySelector('a.next-page[href]'),
        hero.img.closest("a[href]")
      ];
      let nextUrl = null;
      for (const a of nextCandidates) {
        if (!a) continue;
        const resolved = resolveUrl(a.getAttribute("href"));
        if (resolved && resolved !== location.href) {
          nextUrl = resolved;
          break;
        }
      }
      if (nextUrl) {
        return {
          currentImageUrl: hero.url,
          nextPageUrl: nextUrl,
          currentPageHint: null,
          totalPagesHint: null
        };
      }
    }
    return null;
  }

  function mergePageHeaders(bgHeaders) {
    const merged = Object.assign({}, bgHeaders || {});
    if (document.cookie) {
      const cookieKey = Object.keys(merged).find((k) => k.toLowerCase() === "cookie") || "Cookie";
      const map = new Map();
      for (const src of [merged[cookieKey] || "", document.cookie]) {
        for (const part of src.split(";")) {
          const eq = part.indexOf("=");
          if (eq > 0) map.set(part.slice(0, eq).trim(), part.slice(eq + 1).trim());
        }
      }
      if (map.size > 0) {
        merged[cookieKey] = Array.from(map.entries()).map(([k, v]) => `${k}=${v}`).join("; ");
      }
    }
    const hasUa = Object.keys(merged).some((k) => k.toLowerCase() === "user-agent");
    if (!hasUa && navigator.userAgent) {
      merged["User-Agent"] = navigator.userAgent;
    }
    merged["Referer"] = location.href;
    merged["Origin"] = location.origin;
    return merged;
  }

  async function performScan(requestId, bgHeaders) {
    const headers = mergePageHeaders(bgHeaders);
    const title = detectTitle();
    const webtoonImages = scanWebtoonImages();
    const canvasPanels = collectCanvasPanels();
    const canvasCount = canvasPanels.filter((p) => p.canvas !== null).length;
    const mixedPanelCount = canvasPanels.length;
    const galleryIndex = scanGalleryIndex();
    const gallerySingle = scanGallerySingle();

    let recommendedMode = "WEBTOON";
    if (canvasCount >= 2 || (mixedPanelCount >= 2 && canvasCount >= 1) || (mixedPanelCount >= 2 && mixedPanelCount >= webtoonImages.length)) {
      recommendedMode = "CANVAS";
    } else if (galleryIndex && galleryIndex.viewerUrls.length >= 1) {
      recommendedMode = "GALLERY_INDEX";
    } else if (gallerySingle && gallerySingle.nextPageUrl && webtoonImages.length <= 3) {
      recommendedMode = "GALLERY_SINGLE";
    } else if (webtoonImages.length > 0) {
      recommendedMode = "WEBTOON";
    } else if (canvasCount > 0) {
      recommendedMode = "CANVAS";
    }

    postNative({
      event: "scan_result",
      requestId,
      title,
      pageUrl: location.href,
      headers,
      recommendedMode,
      webtoonImages,
      canvasCount,
      mixedPanelCount,
      galleryIndex,
      gallerySingle
    });
  }

  function isCanvasNonBlank(canvas) {
    if (!canvas || canvas.width < 60 || canvas.height < 60) return false;
    try {
      const ctx = canvas.getContext("2d");
      if (!ctx) return true;
      const w = canvas.width;
      const h = canvas.height;
      // Sample 9 points across the canvas to avoid exporting an unrendered blank frame
      const points = [
        [Math.floor(w * 0.2), Math.floor(h * 0.2)],
        [Math.floor(w * 0.5), Math.floor(h * 0.2)],
        [Math.floor(w * 0.8), Math.floor(h * 0.2)],
        [Math.floor(w * 0.2), Math.floor(h * 0.5)],
        [Math.floor(w * 0.5), Math.floor(h * 0.5)],
        [Math.floor(w * 0.8), Math.floor(h * 0.5)],
        [Math.floor(w * 0.2), Math.floor(h * 0.8)],
        [Math.floor(w * 0.5), Math.floor(h * 0.8)],
        [Math.floor(w * 0.8), Math.floor(h * 0.8)]
      ];
      for (const [x, y] of points) {
        const px = ctx.getImageData(x, y, 1, 1).data;
        if (px[3] > 0 && (px[0] !== 0 || px[1] !== 0 || px[2] !== 0)) {
          return true;
        }
      }
      // Also accept pure-black opaque pixels if alpha > 0 at center
      const center = ctx.getImageData(Math.floor(w * 0.5), Math.floor(h * 0.5), 1, 1).data;
      return center[3] > 0;
    } catch (e) {
      // Cross-origin tainted canvas throws SecurityError on getImageData; treat sized canvas as ready
      return true;
    }
  }

  function sleep(ms) {
    return new Promise((r) => setTimeout(r, ms));
  }

  async function waitForPanelReady(panel, maxWaitMs = 6000) {
    const start = Date.now();
    while (Date.now() - start < maxWaitMs) {
      if (captureCancelled) return null;
      const liveCanvas = panel.canvas && document.contains(panel.canvas)
        ? panel.canvas
        : panel.container.querySelector("canvas");
      if (liveCanvas && isCanvasNonBlank(liveCanvas)) {
        return { kind: "canvas", el: liveCanvas };
      }
      const liveImg = panel.img && document.contains(panel.img)
        ? panel.img
        : panel.container.querySelector("img");
      if (liveImg && liveImg.complete && liveImg.naturalWidth >= 150 && !panel.container.querySelector("canvas")) {
        // Give JM scramble scripts a brief beat to swap <img> to <canvas> if they listen to img.onload
        await sleep(220);
        const swappedCanvas = panel.container.querySelector("canvas");
        if (swappedCanvas && isCanvasNonBlank(swappedCanvas)) {
          return { kind: "canvas", el: swappedCanvas };
        }
        return { kind: "img", el: liveImg };
      }
      await sleep(140);
    }
    const fallbackCanvas = panel.container.querySelector("canvas") || panel.canvas;
    if (fallbackCanvas && fallbackCanvas.width >= 60 && fallbackCanvas.height >= 60) {
      return { kind: "canvas", el: fallbackCanvas };
    }
    const fallbackImg = panel.container.querySelector("img") || panel.img;
    if (fallbackImg) {
      return { kind: "img", el: fallbackImg };
    }
    return null;
  }

  function exportCanvasData(canvas, format, quality) {
    const reqFormat = String(format || "jpeg").toLowerCase();
    let dataUrl = "";
    if (reqFormat === "png") {
      dataUrl = canvas.toDataURL("image/png");
    } else if (reqFormat === "webp") {
      dataUrl = canvas.toDataURL("image/webp", quality);
    } else {
      dataUrl = canvas.toDataURL("image/jpeg", quality);
    }
    const comma = dataUrl.indexOf(",");
    if (comma <= 0) return null;
    const header = dataUrl.slice(0, comma).toLowerCase();
    let mimeType = "image/jpeg";
    if (header.includes("image/png")) mimeType = "image/png";
    else if (header.includes("image/webp")) mimeType = "image/webp";
    return { base64Data: dataUrl.slice(comma + 1), mimeType };
  }

  function exportImageViaCanvas(img, format, quality) {
    try {
      const c = document.createElement("canvas");
      c.width = img.naturalWidth;
      c.height = img.naturalHeight;
      const ctx = c.getContext("2d");
      ctx.drawImage(img, 0, 0);
      return exportCanvasData(c, format, quality);
    } catch (e) {
      return null;
    }
  }

  async function performCanvasCapture(msg) {
    const captureId = msg.captureId;
    const format = typeof msg.format === "string" ? msg.format.toLowerCase() : "jpeg";
    const quality = typeof msg.quality === "number" ? Math.min(1.0, Math.max(0.5, msg.quality)) : 0.95;
    activeCaptureId = captureId;
    captureCancelled = false;

    const origScrollX = window.scrollX;
    const origScrollY = window.scrollY;

    try {
      let panels = collectCanvasPanels();
      if (panels.length === 0) {
        // Fall back to webtoon images if user forced Canvas mode on an img page
        const imgs = Array.from(document.querySelectorAll("img")).filter((img) => {
          const url = extractImgUrl(img);
          if (!url) return false;
          const { rect } = getElementDimensions(img);
          return !isLikelyAdOrIcon(img, url, rect);
        });
        panels = imgs.map((img) => ({ container: img.parentElement || img, canvas: null, img }));
      }

      const selected = Array.isArray(msg.selectedIndices) && msg.selectedIndices.length > 0
        ? msg.selectedIndices.map((idx) => panels[idx]).filter(Boolean)
        : panels;

      const totalPages = selected.length;
      if (totalPages === 0) {
        postNative({ event: "canvas_error", captureId, error: "当前页面未找到可捕获的漫画画板" });
        return;
      }

      let capturedCount = 0;
      let failedCount = 0;

      for (let i = 0; i < totalPages; i++) {
        if (captureCancelled || activeCaptureId !== captureId) break;
        const panel = selected[i];
        try {
          panel.container.scrollIntoView({ behavior: "instant", block: "center" });
        } catch (e) {}
        await sleep(180);

        const ready = await waitForPanelReady(panel);
        if (captureCancelled || activeCaptureId !== captureId) break;

        let base64Data = null;
        let fallbackUrl = null;
        let mimeType = "image/jpeg";

        if (ready && ready.kind === "canvas") {
          try {
            const exported = exportCanvasData(ready.el, format, quality);
            if (exported) {
              base64Data = exported.base64Data;
              mimeType = exported.mimeType;
            }
          } catch (e) {
            // Tainted cross-origin canvas -> fall back to associated img URL if present
            const assocImg = panel.container.querySelector("img") || panel.img;
            if (assocImg) fallbackUrl = extractImgUrl(assocImg) || null;
          }
        } else if (ready && ready.kind === "img") {
          // Non-scrambled <img> panel: prefer direct original URL to avoid lossy canvas re-encoding
          fallbackUrl = extractImgUrl(ready.el) || null;
          if (!fallbackUrl) {
            const exported = exportImageViaCanvas(ready.el, format, quality);
            if (exported) {
              base64Data = exported.base64Data;
              mimeType = exported.mimeType;
            }
          }
        }

        if (base64Data || fallbackUrl) {
          capturedCount++;
          const ackPromise = waitForAck(captureId, i);
          postNative({
            event: "canvas_page",
            captureId,
            pageIndex: i,
            totalPages,
            mimeType,
            base64Data,
            fallbackUrl
          });
          await ackPromise;
        } else {
          failedCount++;
        }
      }

      if (!captureCancelled && activeCaptureId === captureId) {
        postNative({
          event: "canvas_done",
          captureId,
          capturedCount,
          failedCount
        });
      }
    } catch (e) {
      postNative({
        event: "canvas_error",
        captureId,
        error: String(e && e.message ? e.message : e)
      });
    } finally {
      try {
        window.scrollTo(origScrollX, origScrollY);
      } catch (e) {}
      if (activeCaptureId === captureId) {
        activeCaptureId = null;
      }
    }
  }

  function handleNativeCommand(msg) {
    switch (msg.cmd) {
      case "scan_comic":
        performScan(msg.requestId || "", msg.bgHeaders);
        break;
      case "start_canvas_capture":
        performCanvasCapture(msg);
        break;
      case "cancel_canvas_capture":
        if (!msg.captureId || msg.captureId === activeCaptureId) {
          captureCancelled = true;
          rejectAllAcks();
        }
        break;
      case "canvas_page_ack": {
        const key = `${msg.captureId}:${msg.pageIndex}`;
        const resolver = pendingAcks.get(key);
        if (resolver) resolver();
        break;
      }
      default:
        break;
    }
  }

  connectPort();
  window.addEventListener("pageshow", () => connectPort());
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "visible") connectPort();
  });
})();
