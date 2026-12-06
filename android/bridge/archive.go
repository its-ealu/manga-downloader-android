package bridge

import (
	"archive/zip"
	"context"
	"fmt"
	"image"
	_ "image/gif"
	_ "image/jpeg"
	"image/png"
	"os"
	"path/filepath"

	// Register additional page formats accepted by the downloader.
	_ "github.com/gen2brain/avif"
	_ "golang.org/x/image/webp"
)

// convertArchiveToPNG rewrites one page at a time to keep decoded images off
// the heap between entries. Run owns cleanup of the staging directory on error.
func convertArchiveToPNG(ctx context.Context, source, target string, events *downloadEvents) error {
	input, err := zip.OpenReader(source)
	if err != nil {
		return err
	}
	defer input.Close()

	output, err := os.CreateTemp(filepath.Dir(target), "png-*.tmp")
	if err != nil {
		return err
	}
	defer output.Close()
	archive := zip.NewWriter(output)
	encoder := png.Encoder{CompressionLevel: png.BestSpeed}
	total := int32(len(input.File))
	events.update("converting", 0, total)
	for i, page := range input.File {
		if err := ctx.Err(); err != nil {
			return err
		}
		entry := fmt.Sprintf("%03d.png", i+1)
		if err := writePNGPage(archive, &encoder, page, entry); err != nil {
			return fmt.Errorf("converting page %d to PNG: %w", i+1, err)
		}
		events.update("converting", int32(i+1), total)
	}
	if err := archive.Close(); err != nil {
		return err
	}
	if err := output.Close(); err != nil {
		return err
	}
	if err := input.Close(); err != nil {
		return err
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	if err := os.Remove(source); err != nil {
		return err
	}
	return os.Rename(output.Name(), target)
}

func writePNGPage(archive *zip.Writer, encoder *png.Encoder, page *zip.File, name string) error {
	reader, err := page.Open()
	if err != nil {
		return err
	}
	defer reader.Close()
	img, _, err := image.Decode(reader)
	if err != nil {
		return err
	}
	writer, err := archive.CreateHeader(&zip.FileHeader{Name: name, Method: zip.Store})
	if err != nil {
		return err
	}
	return encoder.Encode(writer, img)
}
