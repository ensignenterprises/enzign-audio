package setup

import (
	"fmt"
	"io"
	"net/http"
	"strings"

	"rsc.io/qr"

	"github.com/ensignenterprises/enzign-audio/server/internal/platform/httpx"
)

// drawQR answers a pairing link with its QR code as an SVG image.
func drawQR(w http.ResponseWriter, r *http.Request) {
	link, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 2<<10))
	if err != nil || !strings.HasPrefix(string(link), "enzign-audio://pair?") {
		httpx.WriteProblem(w, httpx.NewProblem(http.StatusBadRequest, "", ""))
		return
	}
	image, err := qrImage(string(link))
	if err != nil {
		httpx.WriteProblem(w, httpx.NewProblem(http.StatusBadRequest, "", ""))
		return
	}
	w.Header().Set("Content-Type", "image/svg+xml")
	_, _ = io.WriteString(w, image)
}

// qrImage draws black on white with the border that scanners expect.
func qrImage(text string) (string, error) {
	code, err := qr.Encode(text, qr.L)
	if err != nil {
		return "", err
	}
	const quiet = 4
	size := code.Size + 2*quiet
	var b strings.Builder
	fmt.Fprintf(&b, `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d" shape-rendering="crispEdges">`+
		`<path fill="#fff" d="M0 0h%dv%dH0z"/><path d="`, size, size, size, size)
	for y := range code.Size {
		for x := range code.Size {
			if code.Black(x, y) {
				fmt.Fprintf(&b, "M%d %dh1v1h-1z", x+quiet, y+quiet)
			}
		}
	}
	b.WriteString(`"/></svg>`)
	return b.String(), nil
}
