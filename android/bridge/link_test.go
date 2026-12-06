package bridge

import (
	"encoding/json"
	"testing"

	"github.com/elboletaire/manga-downloader/core"
	"github.com/elboletaire/manga-downloader/grabber"
)

type linkedTestSite struct {
	grabber.Site
	id string
}

func (s linkedTestSite) LinkedID() string { return s.id }

func TestDetailsReportsLinkedChapterIssue(t *testing.T) {
	chapters := grabber.Filterables{&grabber.Chapter{ID: "paid", Locked: true}}
	for _, tc := range []struct {
		id   string
		want string
	}{
		{"paid", "locked"},
		{"missing", "unavailable"},
		{"", ""},
	} {
		listing := &Listing{series: &core.Series{
			Site: linkedTestSite{id: tc.id}, Linked: -1, LinkMissing: tc.id != "", Chapters: chapters,
		}}
		raw, err := listing.Details()
		if err != nil {
			t.Fatal(err)
		}
		var details struct {
			LinkIssue string
		}
		if err := json.Unmarshal([]byte(raw), &details); err != nil {
			t.Fatal(err)
		}
		if details.LinkIssue != tc.want {
			t.Errorf("link issue for %q = %q, want %q", tc.id, details.LinkIssue, tc.want)
		}
	}
}
