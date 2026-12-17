package browse

import "testing"

func TestStoryDate(t *testing.T) {
	for name, want := range map[string]string{
		"Given 2-9-2021 outdoors": "2021-02-09",
		"Speech (2020.2.29).mp3":  "2020-02-29",
		"Event April 2, 2021":     "2021-04-02",
		"3 Feb 1999":              "1999-02-03",
		"7/11/2003":               "2003-07-11",
		"Part 2 of 12 (2021)":     "~",
		"2023-2-29":               "~",
		"12-32-2000":              "~",
		"12345-12-20":             "~",
		"11-11-20221":             "~",
	} {
		if got := storyDate(name); got != want {
			t.Errorf("%q: got %s, want %s", name, got, want)
		}
	}
}
