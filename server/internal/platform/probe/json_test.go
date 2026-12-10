package probe

import (
	"errors"
	"reflect"
	"testing"
	"time"
)

func TestParse(t *testing.T) {
	got, err := parse([]byte(`{
		"format": {
			"format_name": "mov,mp4,m4a,3gp,3g2,mj2",
			"duration": "12.750000",
			"bit_rate": "90000",
			"tags": {
				"TITLE": " Échos de 東京 ", "Artist": "A Narrator", "album": "Test Story",
				"album_artist": "Fixture Readers", "track": "03/12", "disc": "2/4",
				"date": "2024-05-20", "genre": "Fiction", "X-Extra": ""
			}
		},
		"streams": [
			{"codec_type": "video", "codec_name": "png",
			 "disposition": {"attached_pic": 1}, "tags": {"title": "Cover"}},
			{"codec_type": "audio", "codec_name": "aac", "duration": "12.500000",
			 "sample_rate": "48000", "channels": 2, "bit_rate": "80000",
			 "tags": {"TITLE": "Stream title", "X-Extra": "Stream value"}},
			{"codec_type": "audio", "codec_name": "alac", "sample_rate": "96000",
			 "channels": 1, "tags": {"X-Extra": "Alternate stream"}}
		],
		"chapters": [
			{"start_time": "0.000000", "end_time": "5.250000", "tags": {"TITLE": "Opening"}},
			{"start_time": "5.250000", "end_time": "12.750000", "tags": {"title": "終章"}}
		]
	}`))
	if err != nil {
		t.Fatal(err)
	}
	want := Result{
		Container: "mov,mp4,m4a,3gp,3g2,mj2", Codec: "aac",
		Duration: 12750 * time.Millisecond, Bitrate: 80000, SampleRate: 48000, Channels: 2,
		HasCover: true,
		Tags: Tags{
			Title: "Échos de 東京", Artist: "A Narrator", Album: "Test Story", AlbumArtist: "Fixture Readers",
			Track: 3, TrackTotal: 12, Disc: 2, DiscTotal: 4, Year: 2024, Genre: "Fiction",
		},
		RawTags: map[string][]string{
			"TITLE": {" Échos de 東京 ", "Stream title"}, "title": {"Cover"},
			"Artist": {"A Narrator"}, "album": {"Test Story"}, "album_artist": {"Fixture Readers"},
			"track": {"03/12"}, "disc": {"2/4"}, "date": {"2024-05-20"}, "genre": {"Fiction"},
			"X-Extra": {"", "Stream value", "Alternate stream"},
		},
		Chapters: []Chapter{
			{Start: 0, End: 5250 * time.Millisecond, Title: "Opening", RawTags: map[string]string{"TITLE": "Opening"}},
			{Start: 5250 * time.Millisecond, End: 12750 * time.Millisecond, Title: "終章", RawTags: map[string]string{"title": "終章"}},
		},
	}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("got %+v\nwant %+v", got, want)
	}
}

func TestParseTagVariants(t *testing.T) {
	cases := []struct {
		name string
		raw  string
		want Tags
	}{
		{
			name: "Vorbis",
			raw: `"TITLE":"Cover-free", "ARTIST":"Fixture Artist", "ALBUM":"Tones", "ALBUMARTIST":"Various",
				"TRACKNUMBER":"4", "TOTALTRACKS":"12", "DISCNUMBER":"2", "DISCTOTAL":"3",
				"YEAR":"2022", "GENRE":"Synthetic"`,
			want: Tags{
				Title: "Cover-free", Artist: "Fixture Artist", Album: "Tones", AlbumArtist: "Various",
				Track: 4, TrackTotal: 12, Disc: 2, DiscTotal: 3, Year: 2022, Genre: "Synthetic",
			},
		},
		{
			name: "ID3",
			raw: `"TIT2":"Tone", "TPE1":"Fixture Artist", "TALB":"Tones", "TPE2":"Various",
				"TRCK":"3/10", "TPOS":"1/2", "TYER":"2021", "TCON":"Synthetic"`,
			want: Tags{
				Title: "Tone", Artist: "Fixture Artist", Album: "Tones", AlbumArtist: "Various",
				Track: 3, TrackTotal: 10, Disc: 1, DiscTotal: 2, Year: 2021, Genre: "Synthetic",
			},
		},
		{
			name: "MP4",
			raw: `"©nam":"Tone", "©ART":"Fixture Artist", "©alb":"Tones", "aART":"Various",
				"trkn":" 3 / 10 ", "disk":"1/2", "©day":"2024-04-21T00:00:00Z", "©gen":"Synthetic"`,
			want: Tags{
				Title: "Tone", Artist: "Fixture Artist", Album: "Tones", AlbumArtist: "Various",
				Track: 3, TrackTotal: 10, Disc: 1, DiscTotal: 2, Year: 2024, Genre: "Synthetic",
			},
		},
		{
			name: "alternate separators and invalid numbers",
			raw: `"Album Artist":"Various", "track-number":"-1/no", "track_total":"8", "disc":"x/2",
				"disctotal":"3", "date":"unknown"`,
			want: Tags{AlbumArtist: "Various", TrackTotal: 8, DiscTotal: 2},
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got, err := parse([]byte(`{"format":{"format_name":"ogg","duration":"N/A","bit_rate":"24000"},
				"streams":[{"codec_type":"audio","codec_name":"opus","duration":"2.5","sample_rate":"N/A",
				"bit_rate":"N/A","tags":{` + tc.raw + `}}]}`))
			if err != nil {
				t.Fatal(err)
			}
			if got.Tags != tc.want {
				t.Errorf("tags got %+v, want %+v", got.Tags, tc.want)
			}
			if got.Duration != 2500*time.Millisecond || got.Bitrate != 24000 || got.SampleRate != 0 {
				t.Errorf("fallback metadata: duration %v, bitrate %d, sample rate %d", got.Duration, got.Bitrate, got.SampleRate)
			}
		})
	}
}

func TestParseRejectsVideoOnly(t *testing.T) {
	_, err := parse([]byte(`{"format":{"format_name":"mov"},"streams":[{"codec_type":"video","codec_name":"h264"}]}`))
	if !errors.Is(err, ErrInvalidMedia) {
		t.Fatalf("got %v, want %v", err, ErrInvalidMedia)
	}
}

func TestParseRejectsInvalidOutput(t *testing.T) {
	_, err := parse([]byte(`{"format":`))
	if err == nil || errors.Is(err, ErrInvalidMedia) {
		t.Fatalf("got %v, want a metadata decode error", err)
	}
}

func TestParsePrefersDefaultAudioStream(t *testing.T) {
	got, err := parse([]byte(`{"format":{"format_name":"matroska"},"streams":[
		{"codec_type":"audio","codec_name":"mp3","sample_rate":"44100","channels":1,
		 "disposition":{"default":0},"tags":{"title":"Commentary"}},
		{"codec_type":"audio","codec_name":"flac","sample_rate":"48000","channels":2,
		 "disposition":{"default":1},"tags":{"title":"Main"}}]}`))
	if err != nil {
		t.Fatal(err)
	}
	if got.Codec != "flac" || got.SampleRate != 48000 || got.Channels != 2 || got.Tags.Title != "Main" {
		t.Fatalf("got codec %q, %d Hz, %d ch, title %q; want the default stream", got.Codec, got.SampleRate, got.Channels, got.Tags.Title)
	}
}
