package m3u8

import (
	"net/url"
	"regexp"
	"strings"
)

type AdFilterResult struct {
	Playlist            *MediaPlaylist
	RemovedSegmentCount int
}

var adPathRegex = regexp.MustCompile(`(?i)/(ad|ads|adv|advert|promo|commercial|sponsor)(/|[._-])`)

// FilterDiscontinuityAds mirrors M3u8AdFilter.kt: filters mid-roll ad splices
// delimited by #EXT-X-DISCONTINUITY while preserving legitimate multi-part streams.
func FilterDiscontinuityAds(playlist *MediaPlaylist) AdFilterResult {
	if playlist == nil || len(playlist.Segments) == 0 {
		return AdFilterResult{Playlist: playlist}
	}

	groups := make(map[int][]Segment)
	for _, seg := range playlist.Segments {
		groups[seg.DiscontinuityGroup] = append(groups[seg.DiscontinuityGroup], seg)
	}
	if len(groups) < 2 {
		return AdFilterResult{Playlist: playlist}
	}

	totalDuration := 0.0
	durationByHost := make(map[string]float64)
	for _, seg := range playlist.Segments {
		totalDuration += seg.DurationSec
		h := hostOf(seg.URL)
		durationByHost[h] += seg.DurationSec
	}
	if totalDuration < 1.0 {
		totalDuration = 1.0
	}

	dominantHost := ""
	dominantDuration := -1.0
	for h, dur := range durationByHost {
		if dur > dominantDuration {
			dominantDuration = dur
			dominantHost = h
		}
	}
	dominantHostRatio := dominantDuration / totalDuration

	adGroupIDs := make(map[int]struct{})
	for groupID, segs := range groups {
		groupDur := 0.0
		hasExplicitAdPath := false
		allOnForeignHost := dominantHost != "" && dominantHostRatio >= 0.65

		for _, seg := range segs {
			groupDur += seg.DurationSec
			if adPathRegex.MatchString(seg.URL) {
				hasExplicitAdPath = true
			}
			h := hostOf(seg.URL)
			if h == "" || h == dominantHost {
				allOnForeignHost = false
			}
		}

		if hasExplicitAdPath || (len(groups) >= 3 && allOnForeignHost && groupDur <= 45.0) {
			adGroupIDs[groupID] = struct{}{}
		}
	}

	if len(adGroupIDs) == 0 {
		return AdFilterResult{Playlist: playlist}
	}

	kept := make([]Segment, 0, len(playlist.Segments))
	keptDur := 0.0
	for _, seg := range playlist.Segments {
		if _, isAd := adGroupIDs[seg.DiscontinuityGroup]; isAd {
			continue
		}
		seg.Index = len(kept)
		kept = append(kept, seg)
		keptDur += seg.DurationSec
	}

	removed := len(playlist.Segments) - len(kept)
	if len(kept) == 0 || removed <= 0 {
		return AdFilterResult{Playlist: playlist}
	}

	cloned := *playlist
	cloned.Segments = kept
	cloned.TotalDurationSec = keptDur
	return AdFilterResult{
		Playlist:            &cloned,
		RemovedSegmentCount: removed,
	}
}

func hostOf(rawURL string) string {
	u, err := url.Parse(rawURL)
	if err != nil {
		return ""
	}
	return strings.ToLower(u.Hostname())
}
