//go:build demo

package bridge

import (
	"archive/zip"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"image/png"
	"os"
	"path/filepath"
	"testing"

	"github.com/elboletaire/manga-downloader/demo"
)

func TestDownloadCBZ(t *testing.T) {
	t.Setenv("MANGA_DOWNLOADER_DEMO_DELAY", "0.001")
	demo.Install()
	listing, err := Open("https://mangadex.org/title/a25e46ec-30f7-4db6-89df-cacbc1d9a900")
	if err != nil {
		t.Fatal(err)
	}
	details, err := listing.Details()
	if err != nil {
		t.Fatal(err)
	}
	var result struct {
		Chapters []chapterInfo `json:"chapters"`
	}
	if err := json.Unmarshal([]byte(details), &result); err != nil || len(result.Chapters) == 0 {
		t.Fatalf("invalid listing: %v (%s)", err, details)
	}
	id := int32(result.Chapters[0].ID)
	dir := t.TempDir()
	cancelled, err := listing.NewDownload(id, "cbz", false)
	if err != nil {
		t.Fatal(err)
	}
	cancelled.Cancel()
	if _, err := cancelled.Run(dir, nil); !errors.Is(err, context.Canceled) {
		t.Fatalf("cancelled attempt returned %v", err)
	}

	attempt, err := listing.NewDownload(id, "cbz", false)
	if err != nil {
		t.Fatal(err)
	}
	progress := &recordedProgress{}
	path, err := attempt.Run(dir, progress)
	if err != nil {
		t.Fatal(err)
	}
	if filepath.Ext(path) != ".cbz" || !progress.packed || progress.pages == 0 {
		t.Fatalf("unexpected result: %s (%+v)", path, progress)
	}
	archive, err := zip.OpenReader(path)
	if err != nil {
		t.Fatal(err)
	}
	defer archive.Close()
	if len(archive.File) != int(progress.pages) {
		t.Fatalf("archive contains %d files for %d pages", len(archive.File), progress.pages)
	}

	for _, format := range []string{"zip", "cbz"} {
		t.Run(format+" with PNG pages", func(t *testing.T) {
			attempt, err := listing.NewDownload(id, format, true)
			if err != nil {
				t.Fatal(err)
			}
			path, err := attempt.Run(dir, nil)
			if err != nil {
				t.Fatal(err)
			}
			if filepath.Ext(path) != "."+format {
				t.Fatalf("archive has wrong extension: %s", path)
			}
			converted, err := zip.OpenReader(path)
			if err != nil {
				t.Fatal(err)
			}
			defer converted.Close()
			if len(converted.File) != len(archive.File) {
				t.Fatalf("converted archive contains %d files, expected %d", len(converted.File), len(archive.File))
			}
			for i, entry := range converted.File {
				if want := fmt.Sprintf("%03d.png", i+1); entry.Name != want {
					t.Fatalf("page %d has name %s, expected %s", i+1, entry.Name, want)
				}
				reader, err := entry.Open()
				if err != nil {
					t.Fatal(err)
				}
				_, err = png.Decode(reader)
				reader.Close()
				if err != nil {
					t.Fatalf("invalid PNG in %s: %v", entry.Name, err)
				}
			}
		})
	}

	t.Run("cancel during PNG conversion", func(t *testing.T) {
		dir := t.TempDir()
		attempt, err := listing.NewDownload(id, "zip", true)
		if err != nil {
			t.Fatal(err)
		}
		progress := &recordedProgress{cancel: attempt.Cancel}
		if _, err := attempt.Run(dir, progress); !errors.Is(err, context.Canceled) {
			t.Fatalf("cancelled conversion returned %v", err)
		}
		entries, err := os.ReadDir(dir)
		if err != nil || len(entries) != 0 {
			t.Fatalf("cancelled conversion left staged files: %v (%v)", entries, err)
		}
	})
}

type recordedProgress struct {
	pages  int32
	packed bool
	cancel func()
}

func (p *recordedProgress) Update(phase string, completed, _ int32) {
	switch phase {
	case "downloading":
		p.pages = completed
	case "packing":
		p.packed = true
	case "converting":
		if completed == 1 && p.cancel != nil {
			p.cancel()
		}
	}
}
