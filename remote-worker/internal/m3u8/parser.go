package m3u8

import (
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
)

type AudioRendition struct {
	GroupID      string
	Name         string
	Language     string
	URL          string
	IsDefault    bool
	IsAutoSelect bool
}

type Variant struct {
	URL          string
	Bandwidth    int64
	Resolution   string
	Name         string
	AudioGroupID string
	AudioURL     string
}

type KeyInfo struct {
	Method string
	URI    string
	IVHex  string
}

type Segment struct {
	Index              int
	Sequence           int64
	URL                string
	DurationSec        float64
	Key                *KeyInfo
	DiscontinuityGroup int
}

type MasterPlaylist struct {
	Variants        []Variant
	AudioRenditions []AudioRendition
}

type MediaPlaylist struct {
	Segments         []Segment
	InitMapURL       string
	TotalDurationSec float64
	IsLiveStream     bool
}

func (m *MediaPlaylist) IsFmp4() bool {
	return m.InitMapURL != ""
}

func (m *MediaPlaylist) HasAesEncryption() bool {
	for _, s := range m.Segments {
		if s.Key != nil {
			return true
		}
	}
	return false
}

type ParsedPlaylist struct {
	Master *MasterPlaylist
	Media  *MediaPlaylist
}

var attrRegex = regexp.MustCompile(`([A-Z0-9-]+)=("([^"]*)"|([^,]*))`)

func Parse(baseURL string, content string) (*ParsedPlaylist, error) {
	baseParsed, _ := url.Parse(baseURL)
	rawLines := strings.Split(content, "\n")
	lines := make([]string, 0, len(rawLines))
	for _, l := range rawLines {
		t := strings.TrimSpace(l)
		if t != "" {
			lines = append(lines, t)
		}
	}

	isMaster := false
	for _, l := range lines {
		if strings.HasPrefix(l, "#EXT-X-STREAM-INF:") {
			isMaster = true
			break
		}
	}

	if isMaster {
		var audioRenditions []AudioRendition
		for _, line := range lines {
			if strings.HasPrefix(line, "#EXT-X-MEDIA:") {
				attrs := ParseAttributes(strings.TrimPrefix(line, "#EXT-X-MEDIA:"))
				typ := strings.ToUpper(attrs["TYPE"])
				groupID := attrs["GROUP-ID"]
				uri := attrs["URI"]
				if typ == "AUDIO" && groupID != "" && uri != "" {
					name := attrs["NAME"]
					if name == "" {
						name = "Audio"
					}
					audioRenditions = append(audioRenditions, AudioRendition{
						GroupID:      groupID,
						Name:         name,
						Language:     attrs["LANGUAGE"],
						URL:          resolveURL(baseParsed, uri),
						IsDefault:    strings.EqualFold(attrs["DEFAULT"], "YES"),
						IsAutoSelect: strings.EqualFold(attrs["AUTOSELECT"], "YES"),
					})
				}
			}
		}

		bestAudioByGroup := make(map[string]AudioRendition)
		for _, r := range audioRenditions {
			cur, ok := bestAudioByGroup[r.GroupID]
			if !ok {
				bestAudioByGroup[r.GroupID] = r
				continue
			}
			if r.IsDefault && !cur.IsDefault {
				bestAudioByGroup[r.GroupID] = r
			} else if !cur.IsDefault && r.IsAutoSelect && !cur.IsAutoSelect {
				bestAudioByGroup[r.GroupID] = r
			}
		}

		fallbackAudioURL := ""
		for _, r := range audioRenditions {
			if r.IsDefault {
				fallbackAudioURL = r.URL
				break
			}
		}
		if fallbackAudioURL == "" && len(audioRenditions) > 0 {
			fallbackAudioURL = audioRenditions[0].URL
		}

		seenVariantURL := make(map[string]struct{})
		var variants []Variant
		for i := 0; i < len(lines); i++ {
			line := lines[i]
			if strings.HasPrefix(line, "#EXT-X-STREAM-INF:") {
				attrs := ParseAttributes(strings.TrimPrefix(line, "#EXT-X-STREAM-INF:"))
				nextIdx := i + 1
				for nextIdx < len(lines) && strings.HasPrefix(lines[nextIdx], "#") {
					nextIdx++
				}
				if nextIdx < len(lines) && lines[nextIdx] != "" {
					resolved := resolveURL(baseParsed, lines[nextIdx])
					if _, dup := seenVariantURL[resolved]; !dup {
						seenVariantURL[resolved] = struct{}{}
						bw, _ := strconv.ParseInt(attrs["BANDWIDTH"], 10, 64)
						audioGroup, hasAudioAttr := attrs["AUDIO"]
						matchedAudio := ""
						if audioGroup != "" {
							if r, ok := bestAudioByGroup[audioGroup]; ok {
								matchedAudio = r.URL
							} else {
								matchedAudio = fallbackAudioURL
							}
						} else if hasAudioAttr {
							matchedAudio = fallbackAudioURL
						}
						variants = append(variants, Variant{
							URL:          resolved,
							Bandwidth:    bw,
							Resolution:   attrs["RESOLUTION"],
							Name:         attrs["NAME"],
							AudioGroupID: audioGroup,
							AudioURL:     matchedAudio,
						})
					}
					i = nextIdx
				}
			}
		}

		sort.SliceStable(variants, func(i, j int) bool {
			return variants[i].Bandwidth > variants[j].Bandwidth
		})

		return &ParsedPlaylist{
			Master: &MasterPlaylist{
				Variants:        variants,
				AudioRenditions: audioRenditions,
			},
		}, nil
	}

	// Media Playlist
	var mediaSequence int64
	var discontinuityGroup int
	var currentKey *KeyInfo
	var initMapURL string
	var pendingDuration float64
	var hasEndList bool
	var segments []Segment
	var totalDuration float64

	for _, line := range lines {
		switch {
		case line == "#EXT-X-ENDLIST" || strings.EqualFold(line, "#EXT-X-PLAYLIST-TYPE:VOD"):
			hasEndList = true
		case strings.HasPrefix(line, "#EXT-X-MEDIA-SEQUENCE:"):
			v := strings.TrimSpace(strings.TrimPrefix(line, "#EXT-X-MEDIA-SEQUENCE:"))
			if parsedSeq, err := strconv.ParseInt(v, 10, 64); err == nil {
				mediaSequence = parsedSeq
			}
		case line == "#EXT-X-DISCONTINUITY":
			if len(segments) > 0 {
				discontinuityGroup++
			}
		case strings.HasPrefix(line, "#EXT-X-MAP:"):
			attrs := ParseAttributes(strings.TrimPrefix(line, "#EXT-X-MAP:"))
			if uri := attrs["URI"]; uri != "" {
				initMapURL = resolveURL(baseParsed, uri)
			}
		case strings.HasPrefix(line, "#EXT-X-KEY:"):
			attrs := ParseAttributes(strings.TrimPrefix(line, "#EXT-X-KEY:"))
			method := strings.ToUpper(attrs["METHOD"])
			if method == "" {
				method = "NONE"
			}
			if method == "AES-128" && attrs["URI"] != "" {
				k := &KeyInfo{
					Method: method,
					URI:    resolveURL(baseParsed, attrs["URI"]),
					IVHex:  attrs["IV"],
				}
				currentKey = k
			} else {
				currentKey = nil
			}
		case strings.HasPrefix(line, "#EXTINF:"):
			rest := strings.TrimPrefix(line, "#EXTINF:")
			if comma := strings.IndexByte(rest, ','); comma >= 0 {
				rest = rest[:comma]
			}
			if d, err := strconv.ParseFloat(strings.TrimSpace(rest), 64); err == nil {
				pendingDuration = d
			} else {
				pendingDuration = 0
			}
		case !strings.HasPrefix(line, "#"):
			idx := len(segments)
			segments = append(segments, Segment{
				Index:              idx,
				Sequence:           mediaSequence + int64(idx),
				URL:                resolveURL(baseParsed, line),
				DurationSec:        pendingDuration,
				Key:                currentKey,
				DiscontinuityGroup: discontinuityGroup,
			})
			totalDuration += pendingDuration
			pendingDuration = 0
		}
	}

	return &ParsedPlaylist{
		Media: &MediaPlaylist{
			Segments:         segments,
			InitMapURL:       initMapURL,
			TotalDurationSec: totalDuration,
			IsLiveStream:     len(segments) > 0 && !hasEndList,
		},
	}, nil
}

func resolveURL(base *url.URL, raw string) string {
	trimmed := strings.TrimSpace(raw)
	if base == nil {
		return trimmed
	}
	ref, err := url.Parse(trimmed)
	if err != nil {
		return trimmed
	}
	return base.ResolveReference(ref).String()
}

func ParseAttributes(raw string) map[string]string {
	matches := attrRegex.FindAllStringSubmatch(raw, -1)
	out := make(map[string]string, len(matches))
	for _, m := range matches {
		key := m[1]
		val := m[3]
		if val == "" {
			val = m[4]
		}
		out[key] = strings.TrimSpace(val)
	}
	return out
}
