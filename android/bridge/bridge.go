// Package bridge exposes the Go downloader to Kotlin through gomobile.
package bridge

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"

	"github.com/elboletaire/manga-downloader/core"
	"github.com/elboletaire/manga-downloader/grabber"
	"github.com/elboletaire/manga-downloader/options"
)

type chapterInfo struct {
	ID       int      `json:"id"`
	Label    string   `json:"label"`
	Locked   bool     `json:"locked"`
	Number   *float64 `json:"number"`
	Language string   `json:"language"`
	Group    string   `json:"group"`
}

// Listing holds the exact releases found for one URL, including duplicates.
type Listing struct {
	series       *core.Series
	settings     *grabber.Settings
	url          string
	requestedURL string
	mu           sync.Mutex
}

// Open resolves an HTTPS link and fetches its chapter list.
func Open(link string) (*Listing, error) {
	u, err := url.Parse(strings.TrimSpace(link))
	if err != nil || u.Scheme != "https" || u.Hostname() == "" || u.User != nil {
		return nil, errors.New("enter an HTTPS link to a manga series or chapter")
	}
	u.Fragment = ""
	requestedURL := u.String()

	settings := &grabber.Settings{}
	options.Flags(settings)
	settings.MaxConcurrency.Chapters = 1
	settings.MaxConcurrency.Pages = 4
	settings.Language = "all"
	settings.ConvertImages = "none"
	site, reasons := core.Identify(u.String(), settings)
	if site == nil {
		if len(reasons) > 0 {
			return nil, fmt.Errorf("could not identify the source: %w", reasons[0])
		}
		return nil, errors.New("unsupported manga source")
	}
	series, err := core.Open(site, settings)
	if err != nil {
		return nil, err
	}
	if resolved, ok := site.(interface{ SeriesURL() string }); ok {
		if index, err := url.Parse(resolved.SeriesURL()); err == nil && index.Scheme == "https" && index.Host != "" {
			u = index
		}
	}
	u.Fragment = ""
	return &Listing{series: series, settings: settings, url: u.String(), requestedURL: requestedURL}, nil
}

// MatchesSeriesURL identifies saved URLs that belong to this loaded series.
func (l *Listing) MatchesSeriesURL(link string) bool {
	if link == l.url || link == l.requestedURL {
		return true
	}
	site, ok := l.series.Site.(interface{ MatchesSeriesURL(string) bool })
	return ok && site.MatchesSeriesURL(link)
}

// Details describes the listing using stable indices into the original releases.
func (l *Listing) Details() (string, error) {
	chapters := make([]chapterInfo, 0, len(l.series.Chapters))
	for i, chapter := range l.series.Chapters {
		var number *float64
		if n := chapter.GetNumber(); n >= 0 && !grabber.Unnumbered(chapter) && !grabber.WholeVolume(chapter) && !math.IsInf(n, 0) {
			number = &n
		}
		info := chapterInfo{
			ID: i, Label: grabber.ChapterName(chapter),
			Locked: grabber.LockedOf(chapter),
			Number: number,
		}
		if translated, ok := chapter.(interface{ GetLanguage() string }); ok {
			info.Language = translated.GetLanguage()
		}
		if grouped, ok := chapter.(interface{ GetGroup() string }); ok {
			info.Group = grouped.GetGroup()
		}
		chapters = append(chapters, info)
	}
	data, err := json.Marshal(struct {
		Title     string        `json:"title"`
		Linked    int           `json:"linked"`
		Chapters  []chapterInfo `json:"chapters"`
		URL       string        `json:"url"`
		LinkIssue string        `json:"linkIssue,omitempty"`
	}{l.series.Title, l.series.Linked, chapters, l.url, l.linkIssue()})
	return string(data), err
}

func (l *Listing) linkIssue() string {
	if !l.series.LinkMissing {
		return ""
	}
	index, _ := grabber.LinkedIndex(l.series.Site, l.series.Chapters)
	if index >= 0 && grabber.LockedOf(l.series.Chapters[index]) {
		return "locked"
	}
	return "unavailable"
}

// Progress receives download phases and page counts. Calls are serialized.
type Progress interface {
	Update(phase string, completed, total int32)
}

// Download is a single cancellable attempt.
type Download struct {
	listing *Listing
	chapter grabber.Filterable
	ctx     context.Context
	cancel  context.CancelFunc
	format  string
	png     bool
	started atomic.Bool
}

// NewDownload prepares the attempt so it can be cancelled even before Run.
func (l *Listing) NewDownload(index int32, format string, png bool) (*Download, error) {
	if format != "cbz" && format != "zip" {
		return nil, errors.New("unsupported archive format")
	}
	if index < 0 || int(index) >= len(l.series.Chapters) {
		return nil, errors.New("chapter is no longer available")
	}
	chapter := l.series.Chapters[index]
	if grabber.LockedOf(chapter) {
		return nil, errors.New("chapter is locked at the source")
	}
	ctx, cancel := context.WithCancel(context.Background())
	return &Download{listing: l, chapter: chapter, ctx: ctx, cancel: cancel, format: format, png: png}, nil
}

func (d *Download) Cancel() {
	d.cancel()
}

// Run writes one chapter archive under cacheDir and returns its absolute path.
func (d *Download) Run(cacheDir string, progress Progress) (path string, err error) {
	if !d.started.CompareAndSwap(false, true) {
		return "", errors.New("download has already run")
	}
	defer d.cancel()
	l := d.listing
	l.mu.Lock()
	defer l.mu.Unlock()
	if err := d.ctx.Err(); err != nil {
		return "", err
	}
	dir, err := os.MkdirTemp(cacheDir, "chapter-")
	if err != nil {
		return "", err
	}
	defer func() {
		if err != nil {
			_ = os.RemoveAll(dir)
		}
	}()
	l.settings.OutputDir = dir
	events := &downloadEvents{progress: progress}
	events.update("fetching", 0, 0)
	if _, err := l.series.Download(d.ctx, grabber.Filterables{d.chapter}, nil, "", events); err != nil {
		return "", err
	}
	if events.err != nil {
		return "", events.err
	}
	if events.name == "" {
		return "", errors.New("the download produced no archive")
	}
	source := filepath.Join(dir, events.name)
	if !d.png && d.format == "cbz" {
		return source, nil
	}
	target := strings.TrimSuffix(source, filepath.Ext(source)) + "." + d.format
	if d.png {
		err = convertArchiveToPNG(d.ctx, source, target, events)
	} else {
		err = os.Rename(source, target)
	}
	if err != nil {
		return "", err
	}
	return target, nil
}

type downloadEvents struct {
	core.NoEvents
	progress Progress
	mu       sync.Mutex
	pages    int32
	name     string
	err      error
}

func (e *downloadEvents) update(phase string, completed, total int32) {
	if e.progress != nil {
		e.progress.Update(phase, completed, total)
	}
}

func (e *downloadEvents) Started(chapter *grabber.Chapter) {
	e.update("downloading", 0, int32(len(chapter.Pages)))
}

func (e *downloadEvents) Page(chapter *grabber.Chapter, _ int, err error) {
	if err != nil {
		return
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	e.pages++
	e.update("downloading", e.pages, int32(len(chapter.Pages)))
}

func (e *downloadEvents) Archived(chapter *grabber.Chapter) {
	e.update("packing", 0, 0)
}

func (e *downloadEvents) FetchFailed(_ grabber.Filterable, err error)  { e.err = err }
func (e *downloadEvents) FilenameFailed(_ *grabber.Chapter, err error) { e.err = err }
func (e *downloadEvents) DownloadFailed(_ *grabber.Chapter, err error) { e.err = err }

func (e *downloadEvents) Packed(_ *grabber.Chapter, name string, err error) {
	e.name, e.err = name, err
}
