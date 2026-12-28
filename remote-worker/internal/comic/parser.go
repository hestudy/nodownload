package comic

import (
	"html"
	"net/url"
	"regexp"
	"strconv"
	"strings"
)

type ParsedGalleryIndexPage struct {
	ViewerURLs     []string
	PaginationURLs []string
}

type ParsedViewerPage struct {
	ImageURL         string
	NextPageURL      string
	ReloadToken      string
	OriginalImageURL string
}

var (
	ehViewerLinkRe       = regexp.MustCompile(`(?i)<a\b[^>]*href=["']([^"']*/s/[a-zA-Z0-9]+/\d+-\d+[^"']*)["']`)
	ehPaginationLinkRe   = regexp.MustCompile(`(?i)<a\b[^>]*href=["']([^"']*[?&]p=\d+[^"']*)["']`)
	genPaginationLinkRe  = regexp.MustCompile(`(?i)<a\b[^>]*href=["']([^"']*[?&](?:p|page)=\d+[^"']*)["']`)
	anchorWithImgRe      = regexp.MustCompile(`(?is)<a\b[^>]*href=["']([^"']+)["'][^>]*>(.*?)</a>`)
	imgTagRe             = regexp.MustCompile(`(?i)<img\b([^>]+)>`)
	anchorTagRe          = regexp.MustCompile(`(?i)<a\b([^>]+)>`)
	attrRe               = regexp.MustCompile(`([a-zA-Z0-9_:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))`)
	ehReloadTokenRe     = regexp.MustCompile(`(?i)return\s+nl\(\s*['"]([^'"]+)['"]\s*\)`)
	ehFullImgLinkRe     = regexp.MustCompile(`(?i)<a\b[^>]*href=["']([^"']*fullimg(?:\.php)?[^"']*)["']`)
	wrappingAnchorImgRe = regexp.MustCompile(`(?is)<a\b([^>]*)>\s*<img\b([^>]*)>\s*</a>`)
	adOrIconURLRe        = regexp.MustCompile(`(?i)(logo|avatar|icon|favicon|banner|advert|loading|spacer|blank|pixel|1x1|509\.gif|ehgt\.org/g/)`)
	digitsOnlyRe         = regexp.MustCompile(`\d+`)
)

func ParseGalleryIndexPage(body, baseURL string) ParsedGalleryIndexPage {
	viewerSet := make(map[string]struct{})
	viewerOrder := make([]string, 0)
	pagSet := make(map[string]struct{})
	pagOrder := make([]string, 0)

	for _, m := range ehViewerLinkRe.FindAllStringSubmatch(body, -1) {
		if resolved := ResolveURL(baseURL, html.UnescapeString(m[1])); resolved != "" {
			if _, ok := viewerSet[resolved]; !ok {
				viewerSet[resolved] = struct{}{}
				viewerOrder = append(viewerOrder, resolved)
			}
		}
	}

	if len(viewerOrder) > 0 {
		for _, m := range ehPaginationLinkRe.FindAllStringSubmatch(body, -1) {
			if resolved := ResolveURL(baseURL, html.UnescapeString(m[1])); resolved != "" && resolved != baseURL {
				if _, ok := pagSet[resolved]; !ok {
					pagSet[resolved] = struct{}{}
					pagOrder = append(pagOrder, resolved)
				}
			}
		}
		return ParsedGalleryIndexPage{
			ViewerURLs:     viewerOrder,
			PaginationURLs: pagOrder,
		}
	}

	// Generic thumbnail gallery
	baseParsed, _ := url.Parse(baseURL)
	groups := make(map[string][]string)
	groupSeen := make(map[string]map[string]struct{})
	for _, m := range anchorWithImgRe.FindAllStringSubmatch(body, -1) {
		if !strings.Contains(strings.ToLower(m[2]), "<img") {
			continue
		}
		resolved := ResolveURL(baseURL, html.UnescapeString(m[1]))
		if resolved == "" || resolved == baseURL {
			continue
		}
		u, err := url.Parse(resolved)
		if err != nil {
			continue
		}
		if baseParsed != nil && !strings.EqualFold(u.Host, baseParsed.Host) {
			continue
		}
		segs := splitPathSegments(u.Path)
		if len(segs) < 2 {
			continue
		}
		key := strings.Join(segs[:len(segs)-1], "/") + "|len:" + strconv.Itoa(len(segs))
		if _, ok := groupSeen[key]; !ok {
			groupSeen[key] = make(map[string]struct{})
		}
		if _, exists := groupSeen[key][resolved]; !exists {
			groupSeen[key][resolved] = struct{}{}
			groups[key] = append(groups[key], resolved)
		}
	}

	var best []string
	for _, list := range groups {
		if len(list) > len(best) {
			best = list
		}
	}
	if len(best) >= 2 {
		viewerOrder = append(viewerOrder, best...)
	}

	for _, m := range genPaginationLinkRe.FindAllStringSubmatch(body, -1) {
		if resolved := ResolveURL(baseURL, html.UnescapeString(m[1])); resolved != "" && resolved != baseURL {
			if _, ok := pagSet[resolved]; !ok {
				pagSet[resolved] = struct{}{}
				pagOrder = append(pagOrder, resolved)
			}
		}
	}

	return ParsedGalleryIndexPage{
		ViewerURLs:     viewerOrder,
		PaginationURLs: pagOrder,
	}
}

func ParseViewerPage(body, baseURL string) ParsedViewerPage {
	reloadToken := ""
	if m := ehReloadTokenRe.FindStringSubmatch(body); len(m) > 1 {
		reloadToken = strings.TrimSpace(m[1])
	}
	originalImageURL := ""
	if m := ehFullImgLinkRe.FindStringSubmatch(body); len(m) > 1 {
		originalImageURL = ResolveURL(baseURL, html.UnescapeString(m[1]))
	}

	bestImage := ""
	bestImageScore := -1
	for _, m := range imgTagRe.FindAllStringSubmatch(body, -1) {
		attrs := parseAttrs(m[1])
		id := strings.ToLower(attrs["id"])
		cls := strings.ToLower(attrs["class"])
		rawSrc := firstNonEmpty(attrs["data-original"], attrs["data-src"], attrs["data-lazy-src"], attrs["src"])
		if rawSrc == "" {
			continue
		}
		resolved := ResolveURL(baseURL, html.UnescapeString(rawSrc))
		if resolved == "" || adOrIconURLRe.MatchString(resolved) {
			continue
		}

		score := 10
		if id == "img" {
			score += 1000
		}
		if containsAny(id, "comic", "manga", "page", "image") {
			score += 200
		}
		if containsAny(cls, "comic", "manga", "page", "fit") {
			score += 120
		}
		w := parseIntAttr(attrs["width"])
		if w == 0 {
			w = extractStylePx(attrs["style"], "width")
		}
		h := parseIntAttr(attrs["height"])
		if h == 0 {
			h = extractStylePx(attrs["style"], "height")
		}
		if w > 0 && w <= 200 && h > 0 && h <= 200 {
			score -= 500
		}
		if w >= 400 || h >= 400 {
			score += 300
		}
		lowerRes := strings.ToLower(resolved)
		if strings.Contains(lowerRes, "/h/") || strings.Contains(lowerRes, "/keystamp=") {
			score += 250
		}
		if score > bestImageScore {
			bestImageScore = score
			bestImage = resolved
		}
	}

	nextPageURL := ""
	bestNextPrio := -1
	for _, m := range anchorTagRe.FindAllStringSubmatch(body, -1) {
		attrs := parseAttrs(m[1])
		href := ResolveURL(baseURL, html.UnescapeString(attrs["href"]))
		if href == "" || href == baseURL {
			continue
		}
		id := strings.ToLower(attrs["id"])
		rel := strings.ToLower(attrs["rel"])
		cls := strings.ToLower(attrs["class"])
		title := strings.ToLower(attrs["title"])

		prio := -1
		switch {
		case id == "next":
			prio = 100
		case hasWord(rel, "next"):
			prio = 90
		case hasAnyWord(cls, "next", "next-page", "btn-next"):
			prio = 80
		case strings.Contains(title, "next") || strings.Contains(title, "下一"):
			prio = 70
		}
		if prio > bestNextPrio {
			bestNextPrio = prio
			nextPageURL = href
		}
	}

	if nextPageURL == "" && bestImage != "" {
		for _, m := range wrappingAnchorImgRe.FindAllStringSubmatch(body, -1) {
			aAttrs := parseAttrs(m[1])
			imgAttrs := parseAttrs(m[2])
			imgSrc := firstNonEmpty(imgAttrs["data-original"], imgAttrs["data-src"], imgAttrs["src"])
			if imgSrc != "" && ResolveURL(baseURL, html.UnescapeString(imgSrc)) == bestImage {
				if href := ResolveURL(baseURL, html.UnescapeString(aAttrs["href"])); href != "" && href != baseURL {
					nextPageURL = href
					break
				}
			}
		}
	}

	return ParsedViewerPage{
		ImageURL:         bestImage,
		NextPageURL:      nextPageURL,
		ReloadToken:      reloadToken,
		OriginalImageURL: originalImageURL,
	}
}

func AppendQueryParam(rawURL, key, value string) string {
	sep := "?"
	if strings.Contains(rawURL, "?") {
		sep = "&"
	}
	return rawURL + sep + key + "=" + value
}

func ResolveURL(baseURL, raw string) string {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" ||
		strings.HasPrefix(strings.ToLower(trimmed), "javascript:") ||
		strings.HasPrefix(strings.ToLower(trimmed), "data:") ||
		strings.HasPrefix(trimmed, "#") {
		return ""
	}
	base, err := url.Parse(baseURL)
	if err != nil {
		return ""
	}
	ref, err := url.Parse(trimmed)
	if err != nil {
		return ""
	}
	resolved := base.ResolveReference(ref)
	if resolved.Scheme != "http" && resolved.Scheme != "https" {
		return ""
	}
	return resolved.String()
}

func parseAttrs(block string) map[string]string {
	res := make(map[string]string)
	for _, m := range attrRe.FindAllStringSubmatch(block, -1) {
		k := strings.ToLower(m[1])
		v := firstNonEmpty(m[2], m[3], m[4])
		res[k] = v
	}
	return res
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			return v
		}
	}
	return ""
}

func containsAny(s string, subs ...string) bool {
	for _, sub := range subs {
		if strings.Contains(s, sub) {
			return true
		}
	}
	return false
}

func hasWord(s, target string) bool {
	for _, tok := range strings.Fields(s) {
		if tok == target {
			return true
		}
	}
	return false
}

func hasAnyWord(s string, targets ...string) bool {
	for _, tok := range strings.Fields(s) {
		for _, t := range targets {
			if tok == t {
				return true
			}
		}
	}
	return false
}

func parseIntAttr(v string) int {
	m := digitsOnlyRe.FindString(v)
	if m == "" {
		return 0
	}
	n, _ := strconv.Atoi(m)
	return n
}

func extractStylePx(style, prop string) int {
	if style == "" {
		return 0
	}
	re := regexp.MustCompile(`(?i)(?:^|;)\s*` + prop + `\s*:\s*(\d+)px`)
	if m := re.FindStringSubmatch(style); len(m) > 1 {
		n, _ := strconv.Atoi(m[1])
		return n
	}
	return 0
}

func splitPathSegments(p string) []string {
	raw := strings.Split(p, "/")
	out := make([]string, 0, len(raw))
	for _, s := range raw {
		if s != "" {
			out = append(out, s)
		}
	}
	return out
}
