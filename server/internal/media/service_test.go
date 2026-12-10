package media

import "testing"

func TestMP4NegotiationRequiresRecognizedMajorBrand(t *testing.T) {
	formats := "mp4:aac"
	for _, tc := range []struct {
		brand     string
		transcode bool
	}{
		{"M4A ", false}, {"M4B ", false}, {"isom", false}, {"iso6", false}, {"mp42", false},
		{"qt  ", true}, {"", true}, {"none", true},
	} {
		t.Run(tc.brand, func(t *testing.T) {
			source := Source{Container: "mov,mp4,m4a,3gp,3g2,mj2", Codec: "aac", Brand: tc.brand}
			contentType, transcode, err := representation(source, &formats)
			if contentType != "audio/mp4" || transcode != tc.transcode || err != nil {
				t.Fatalf("negotiation = %q, transcode %t, %v", contentType, transcode, err)
			}
		})
	}
}
