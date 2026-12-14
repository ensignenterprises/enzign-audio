package localaudio

// Local Audio's media kinds, as stored in its per-person tables.
const (
	kindRecording = "recording"
	kindRelease   = "release"
	kindEdition   = "spoken_edition"
)

// Account is a Local Audio admin or listener account. Guests are never read.
type Account struct {
	ID          string
	Name        string
	Admin       bool
	Theme       string
	CreatedAtMS int64
}

type root struct {
	ID, Name, Path, Kind string
}

type asset struct {
	ID, RootID, RelPath string
	Size                int64
	DurationMS          int64
	MediaKind           string
	SHA256              string
}

// item is a reference to a Local Audio media item.
type item struct {
	Kind, ID string
}

// tags describe a recording, for the tag fallback and the report.
type tags struct {
	Title, Artist, Album string
	DurationMS           int64
}

type part struct {
	AssetID                                  string
	GlobalStartMS, GlobalEndMS, AssetStartMS int64
}

type srcFavorite struct {
	UserID      string
	Item        item
	CreatedAtMS int64
}

type srcPlaylist struct {
	ID, UserID, Name         string
	CreatedAtMS, UpdatedAtMS int64
	Items                    []item
}

type srcProgress struct {
	UserID                 string
	Item                   item
	PositionMS, DurationMS int64
	State                  string
	Rate                   float64
	Hidden                 bool
	UpdatedAtMS            int64
	FinishedAtMS           int64 // 0 when not finished
}

type srcBookmark struct {
	UserID      string
	Item        item
	PositionMS  int64
	Label, Note string
	CreatedAtMS int64
}

type srcPlay struct {
	UserID     string
	Item       item
	PlayedAtMS int64
}

// snapshot is everything the planner reads from Local Audio.
type snapshot struct {
	Accounts          []Account
	Roots             []root
	Assets            []asset
	RecordingAssets   map[string][]string // recording -> assets, preferred first
	AssetRecording    map[string]string   // asset -> recording
	RecordingTags     map[string]tags
	ReleaseRecordings map[string][]string // release -> recordings in order
	EditionParts      map[string][]part   // edition -> parts in order
	Titles            map[item]string     // release and edition titles
	Favorites         []srcFavorite
	Playlists         []srcPlaylist
	Progress          []srcProgress
	Bookmarks         []srcBookmark
	Plays             []srcPlay
}
