package library

import (
	"bytes"
	"image"
	"image/jpeg"
	_ "image/png" // Accept PNG covers as well as JPEG.

	"golang.org/x/image/draw"
)

const maxCoverPixels = 12_000_000

// thumbnailEdges are the prepared sizes, largest first: a full player, a
// shelf and a list row on a phone.
var thumbnailEdges = []int{768, 384, 192}

// thumbnailEdge returns the smallest prepared size with at least the pixels
// asked for, or the largest.
func thumbnailEdge(pixels *int) int {
	edge := thumbnailEdges[0]
	if pixels != nil {
		for _, smaller := range thumbnailEdges[1:] {
			if smaller >= *pixels {
				edge = smaller
			}
		}
	}
	return edge
}

// thumbnails encodes a picture at every prepared size, without its metadata.
// It returns nothing for a picture that is broken or too large.
func thumbnails(data []byte) map[int][]byte {
	if len(data) == 0 || len(data) > maxCoverBytes {
		return nil
	}
	cfg, format, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil || (format != "jpeg" && format != "png") || cfg.Width <= 0 || cfg.Height <= 0 || cfg.Width > maxCoverPixels/cfg.Height {
		return nil
	}
	picture, _, err := image.Decode(bytes.NewReader(data))
	if err != nil {
		return nil
	}
	sizes := make(map[int][]byte, len(thumbnailEdges))
	for _, edge := range thumbnailEdges {
		// Each size starts from the one before, which is quicker than the original.
		picture = shrink(picture, edge)
		var out bytes.Buffer
		if jpeg.Encode(&out, picture, &jpeg.Options{Quality: 85}) != nil {
			return nil
		}
		sizes[edge] = out.Bytes()
	}
	return sizes
}

func shrink(picture image.Image, edge int) image.Image {
	width, height := picture.Bounds().Dx(), picture.Bounds().Dy()
	longest := max(width, height)
	if longest <= edge {
		return picture
	}
	small := image.NewRGBA(image.Rect(0, 0, max(1, width*edge/longest), max(1, height*edge/longest)))
	draw.BiLinear.Scale(small, small.Bounds(), picture, picture.Bounds(), draw.Src, nil)
	return small
}
