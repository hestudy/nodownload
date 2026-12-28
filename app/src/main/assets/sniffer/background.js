const NATIVE_APP = "sniffer";
const MIN_MP4_BYTES = 500 * 1024;
const MAX_M3U8_BYTES = 2 * 1024 * 1024;

// Exclude stylesheet / script / font / image / beacon / websocket so CSS & assets
// never block on WebExtension IPC round-trips (eliminates FOUC / unstyled flashes).
const SNIFF_REQUEST_FILTER = {
  urls: ["<all_urls>"],
  types: ["media", "xmlhttprequest", "other", "object", "sub_frame", "main_frame"]
};

// requestId -> { headers, pageUrl }
const pendingRequests = new Map();
// origin -> latest main_frame request headers (preserves HttpOnly cookies, UA, Accept-Language)
const originHeaders = new Map();
const MAX_ORIGIN_HEADERS = 100;

function recordOriginHeaders(url, headersMap) {
  try {
    const origin = new URL(url).origin;
    if (originHeaders.has(origin)) {
      originHeaders.delete(origin);
    }
    originHeaders.set(origin, headersMap);
    if (originHeaders.size > MAX_ORIGIN_HEADERS) {
      const oldest = originHeaders.keys().next().value;
      if (oldest) originHeaders.delete(oldest);
    }
  } catch (e) {}
}

function getHeadersForUrl(url) {
  try {
    const origin = new URL(url).origin;
    return originHeaders.get(origin) || {};
  } catch (e) {
    return {};
  }
}

function mergeCookieHeader(existingCookie, newPairs) {
  const map = new Map();
  if (existingCookie) {
    for (const part of existingCookie.split(";")) {
      const eq = part.indexOf("=");
      if (eq > 0) {
        map.set(part.slice(0, eq).trim(), part.slice(eq + 1).trim());
      }
    }
  }
  for (const [k, v] of newPairs) {
    if (k) map.set(k, v);
  }
  return Array.from(map.entries()).map(([k, v]) => `${k}=${v}`).join("; ");
}

function recordSetCookiesFromResponse(url, responseHeaders = []) {
  try {
    const origin = new URL(url).origin;
    const pairs = [];
    for (const h of responseHeaders) {
      if (!h.name || h.name.toLowerCase() !== "set-cookie" || !h.value) continue;
      const first = h.value.split(";")[0];
      const eq = first.indexOf("=");
      if (eq > 0) {
        pairs.push([first.slice(0, eq).trim(), first.slice(eq + 1).trim()]);
      }
    }
    if (pairs.length === 0) return;
    const existing = Object.assign({}, originHeaders.get(origin) || {});
    const cookieKey = Object.keys(existing).find((k) => k.toLowerCase() === "cookie") || "Cookie";
    existing[cookieKey] = mergeCookieHeader(existing[cookieKey] || "", pairs);
    recordOriginHeaders(url, existing);
  } catch (e) {}
}

// Relay bridge between Android native app ("comic") and content scripts ("comic_tab").
// GeckoView 133 requires connectNative() to originate from the background addon_child context.
const comicContentPorts = new Map(); // portKey -> { port, url, tabId, lastActive }
const capturePortById = new Map(); // captureId -> portKey
let nativeComicPort = null;

function pickContentPort(targetUrl) {
  let exact = null;
  let fallback = null;
  for (const [key, entry] of comicContentPorts.entries()) {
    if (targetUrl && entry.url === targetUrl) {
      if (!exact || entry.lastActive > exact.entry.lastActive) {
        exact = { key, entry };
      }
    }
    if (!fallback || entry.lastActive > fallback.entry.lastActive) {
      fallback = { key, entry };
    }
  }
  return exact || fallback;
}

function ensureNativeComicPort() {
  if (nativeComicPort) return nativeComicPort;
  try {
    nativeComicPort = browser.runtime.connectNative("comic");
    nativeComicPort.onMessage.addListener((msg) => {
      if (!msg || typeof msg !== "object") return;
      if (msg.cmd === "canvas_page_ack" || msg.cmd === "cancel_canvas_capture") {
        const key = capturePortById.get(msg.captureId);
        const entry = key ? comicContentPorts.get(key) : null;
        if (entry) {
          try {
            entry.port.postMessage(msg);
          } catch (e) {}
        }
        if (msg.cmd === "cancel_canvas_capture") {
          capturePortById.delete(msg.captureId);
        }
        return;
      }

      const chosen = pickContentPort(msg.targetUrl || "");
      if (!chosen) {
        try {
          if (msg.cmd === "scan_comic") {
            nativeComicPort.postMessage({
              event: "scan_error",
              requestId: msg.requestId || "",
              error: "页面尚未连接扩展，请等待网页加载完成或刷新页面后重试"
            });
          } else if (msg.cmd === "start_canvas_capture") {
            nativeComicPort.postMessage({
              event: "canvas_error",
              captureId: msg.captureId || "",
              error: "目标漫画标签页未连接，请切回该页面后重试"
            });
          }
        } catch (e) {}
        return;
      }

      if (msg.cmd === "start_canvas_capture" && msg.captureId) {
        capturePortById.set(msg.captureId, chosen.key);
      }

      const forwarded = Object.assign({}, msg, {
        bgHeaders: getHeadersForUrl(chosen.entry.url)
      });
      try {
        chosen.entry.port.postMessage(forwarded);
      } catch (e) {
        comicContentPorts.delete(chosen.key);
      }
    });
    nativeComicPort.onDisconnect.addListener(() => {
      nativeComicPort = null;
      setTimeout(() => ensureNativeComicPort(), 500);
    });
  } catch (e) {
    nativeComicPort = null;
  }
  return nativeComicPort;
}

browser.runtime.onConnect.addListener((contentPort) => {
  if (!contentPort || contentPort.name !== "comic_tab") return;
  const tabId = contentPort.sender && contentPort.sender.tab ? contentPort.sender.tab.id : -1;
  const initUrl = (contentPort.sender && (contentPort.sender.url || (contentPort.sender.tab && contentPort.sender.tab.url))) || "";
  const portKey = `${tabId}:${Date.now()}:${Math.random().toString(36).slice(2, 7)}`;

  comicContentPorts.set(portKey, {
    port: contentPort,
    url: initUrl,
    tabId,
    lastActive: Date.now()
  });
  ensureNativeComicPort();

  contentPort.onMessage.addListener((msg) => {
    if (!msg || typeof msg !== "object") return;
    const entry = comicContentPorts.get(portKey);
    if (entry) {
      if (msg.pageUrl) entry.url = msg.pageUrl;
      entry.lastActive = Date.now();
    }
    if (msg.event === "hello") return;
    if (msg.event === "canvas_done" || msg.event === "canvas_error") {
      if (msg.captureId) capturePortById.delete(msg.captureId);
    }
    const np = ensureNativeComicPort();
    if (np) {
      try {
        np.postMessage(msg);
      } catch (e) {}
    }
  });

  contentPort.onDisconnect.addListener(() => {
    comicContentPorts.delete(portKey);
    for (const [cid, key] of capturePortById.entries()) {
      if (key === portKey) capturePortById.delete(cid);
    }
  });
});

ensureNativeComicPort();

function headersToMap(headers = []) {
  const map = {};
  for (const h of headers) {
    if (h.name && h.value !== undefined) {
      map[h.name] = h.value;
    }
  }
  return map;
}

function getHeader(headers = [], targetName) {
  const lower = targetName.toLowerCase();
  const found = headers.find((h) => h.name && h.name.toLowerCase() === lower);
  return found && found.value ? found.value : "";
}

function parseTotalSize(responseHeaders) {
  const range = getHeader(responseHeaders, "content-range");
  const rangeMatch = range.match(/\/(\d+)$/);
  if (rangeMatch) {
    return parseInt(rangeMatch[1], 10);
  }
  const len = getHeader(responseHeaders, "content-length");
  if (len && /^\d+$/.test(len.trim())) {
    return parseInt(len.trim(), 10);
  }
  return null;
}

function concatChunks(chunks, totalLength) {
  const merged = new Uint8Array(totalLength);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return merged;
}

function startsWithExtM3u(bytes) {
  // Skip optional UTF-8 BOM and leading ASCII whitespace
  let i = 0;
  if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
    i = 3;
  }
  while (i < bytes.length && (bytes[i] === 0x20 || bytes[i] === 0x09 || bytes[i] === 0x0a || bytes[i] === 0x0d)) {
    i++;
  }
  // "#EXTM3U" -> 0x23 0x45 0x58 0x54 0x4d 0x33 0x55
  if (bytes.length - i < 7) {
    return bytes.length > i && bytes[i] === 0x23; // Wait for next chunk if first chunk was tiny
  }
  return (
    bytes[i] === 0x23 &&
    bytes[i + 1] === 0x45 &&
    bytes[i + 2] === 0x58 &&
    bytes[i + 3] === 0x54 &&
    bytes[i + 4] === 0x4d &&
    bytes[i + 5] === 0x33 &&
    bytes[i + 6] === 0x55
  );
}

function isDefinitelyNotPlaylist(ct, pathNoQuery, urlLower) {
  if (
    ct.includes("text/html") ||
    ct.includes("text/css") ||
    ct.includes("javascript") ||
    ct.includes("application/json") ||
    ct.includes("text/event-stream") ||
    ct.includes("multipart/") ||
    ct.includes("application/x-www-form-urlencoded") ||
    ct.includes("image/") ||
    ct.includes("font/") ||
    ct.includes("video/") ||
    ct.includes("audio/") ||
    ct.includes("application/wasm")
  ) {
    return true;
  }
  if (
    urlLower.includes("/cdn-cgi/") ||
    urlLower.includes("challenges.cloudflare.com") ||
    urlLower.includes("hcaptcha.com") ||
    urlLower.includes("recaptcha")
  ) {
    return true;
  }
  return /\.(js|css|png|jpg|jpeg|webp|gif|svg|ico|woff2?|ttf|mp4|webm|ts|m4s|key)$/.test(pathNoQuery);
}

function emitEvent(payload) {
  try {
    browser.runtime.sendNativeMessage(NATIVE_APP, payload);
  } catch (e) {
    // Ignore transient native messaging errors during page unload
  }
}

function emitMedia(details, reqMeta, type, contentLength, rawM3u8Text, filteredReason) {
  emitEvent({
    url: details.url,
    type,
    pageUrl: (reqMeta && reqMeta.pageUrl) || details.documentUrl || details.originUrl || "",
    headers: (reqMeta && reqMeta.headers) || {},
    contentLength: contentLength !== null && contentLength !== undefined ? contentLength : -1,
    rawM3u8Text: rawM3u8Text || null,
    filteredReason: filteredReason || null,
    timestamp: Date.now()
  });
}

// 1. Capture complete outgoing request headers (Cookie, Referer, Origin, UA, auth headers)
browser.webRequest.onSendHeaders.addListener(
  (details) => {
    const mapped = headersToMap(details.requestHeaders);
    pendingRequests.set(details.requestId, {
      headers: mapped,
      pageUrl: details.documentUrl || details.originUrl || ""
    });
    if (details.type === "main_frame" && details.url) {
      recordOriginHeaders(details.url, mapped);
    }
  },
  SNIFF_REQUEST_FILTER,
  ["requestHeaders"]
);

// 2. Classify MP4 / M3U8 (including obfuscated extensionless M3U8 via zero-overhead first-chunk peek)
browser.webRequest.onHeadersReceived.addListener(
  (details) => {
    if (details.type === "main_frame" && details.url && details.responseHeaders) {
      recordSetCookiesFromResponse(details.url, details.responseHeaders);
    }
    if (details.statusCode < 200 || details.statusCode >= 300) {
      return;
    }

    const reqMeta = pendingRequests.get(details.requestId);
    const ct = getHeader(details.responseHeaders, "content-type").toLowerCase();
    const urlLower = details.url.toLowerCase();
    const pathNoQuery = urlLower.split("?")[0];
    const contentRange = getHeader(details.responseHeaders, "content-range").toLowerCase();
    const totalSize = parseTotalSize(details.responseHeaders);

    // Case A: Direct MP4 video
    const isMp4 =
      ct.includes("video/mp4") ||
      (pathNoQuery.endsWith(".mp4") && !ct.includes("text/html") && !ct.includes("application/json")) ||
      (ct.includes("application/octet-stream") &&
        contentRange.startsWith("bytes ") &&
        !pathNoQuery.endsWith(".ts") &&
        !pathNoQuery.endsWith(".m4s"));

    if (isMp4) {
      if (totalSize !== null && totalSize < MIN_MP4_BYTES) {
        emitMedia(details, reqMeta, "MP4", totalSize, null, "small_clip");
      } else {
        emitMedia(details, reqMeta, "MP4", totalSize, null, null);
      }
      return;
    }

    // Case B1: Explicit M3U8 hint via Content-Type or URL
    const explicitM3u8 =
      ct.includes("mpegurl") ||
      pathNoQuery.endsWith(".m3u8") ||
      ((ct.includes("text/plain") || ct.includes("application/octet-stream")) && urlLower.includes("m3u8"));

    // Case B2: Obfuscated / extensionless GET XHR or fetch playlist candidate (<= 2MB, non-asset MIME)
    const isGetMethod = !details.method || details.method.toUpperCase() === "GET";
    const obfuscatedCandidate =
      !explicitM3u8 &&
      isGetMethod &&
      (details.type === "xmlhttprequest" || details.type === "other" || details.type === "media") &&
      (totalSize === null || totalSize <= MAX_M3U8_BYTES) &&
      !isDefinitelyNotPlaylist(ct, pathNoQuery, urlLower);

    if (!explicitM3u8 && !obfuscatedCandidate) {
      return;
    }

    let filter;
    try {
      filter = browser.webRequest.filterResponseData(details.requestId);
    } catch (e) {
      if (explicitM3u8) {
        emitMedia(details, reqMeta, "M3U8", null, null, null);
      }
      return;
    }

    const chunks = [];
    let totalBytes = 0;
    let confirmedHeader = false;
    let rejected = false;

    filter.ondata = (event) => {
      // Always forward immediately so playback incurs zero delay
      filter.write(event.data);
      if (rejected) return;

      const copy = new Uint8Array(event.data.slice(0));
      if (!confirmedHeader) {
        if (!startsWithExtM3u(copy)) {
          // Not an M3U8 playlist -> immediately detach filter to keep C++ fast-path zero-cost
          rejected = true;
          chunks.length = 0;
          try {
            filter.disconnect();
          } catch (e) {}
          return;
        }
        if (copy.byteLength >= 7) {
          confirmedHeader = true;
        }
      }

      totalBytes += copy.byteLength;
      if (totalBytes <= MAX_M3U8_BYTES) {
        chunks.push(copy);
      } else {
        rejected = true;
        chunks.length = 0;
        try {
          filter.disconnect();
        } catch (e) {}
      }
    };

    filter.onstop = () => {
      try {
        filter.close();
      } catch (e) {}
      if (!rejected && totalBytes > 0) {
        try {
          const text = new TextDecoder("utf-8").decode(concatChunks(chunks, totalBytes));
          if (text.trimStart().startsWith("#EXTM3U")) {
            emitMedia(details, reqMeta, "M3U8", null, text, null);
          }
        } catch (e) {
          // Non-UTF8 payload, ignore
        }
      }
    };

    filter.onerror = () => {
      chunks.length = 0;
    };
  },
  SNIFF_REQUEST_FILTER,
  ["blocking", "responseHeaders"]
);

const cleanup = (details) => {
  pendingRequests.delete(details.requestId);
};
browser.webRequest.onCompleted.addListener(cleanup, SNIFF_REQUEST_FILTER);
browser.webRequest.onErrorOccurred.addListener(cleanup, SNIFF_REQUEST_FILTER);
