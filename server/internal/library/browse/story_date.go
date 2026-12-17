package browse

import (
	"regexp"
	"time"
)

// Match complete dates inside a title, without interpreting a part number
// or a standalone year as the date a story was given.
const monthName = "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"

var storyDates = regexp.MustCompile("(?i)(?:^|[^0-9])(" +
	"[0-9]{4}[-._ /][0-9]{1,2}[-._ /][0-9]{1,2}|" +
	"[0-9]{1,2}[-._ /][0-9]{1,2}[-._ /][0-9]{4}|" +
	monthName + "[ ._-]+[0-9]{1,2},?[ _-]+[0-9]{4}|" +
	"[0-9]{1,2}[ ._-]+" + monthName + ",?[ ._-]+[0-9]{4})(?:$|[^0-9])")

var dateSeparator = regexp.MustCompile("[-._ /,]+")

func storyDate(names ...string) string {
	for _, name := range names {
		for _, match := range storyDates.FindAllStringSubmatch(name, -1) {
			date := dateSeparator.ReplaceAllString(match[1], " ")
			for _, layout := range []string{"2006 1 2", "1 2 2006", "Jan 2 2006", "January 2 2006", "2 Jan 2006", "2 January 2006"} {
				if parsed, err := time.Parse(layout, date); err == nil && parsed.Year() > 0 {
					return parsed.Format(time.DateOnly)
				}
			}
		}
	}
	return "~" // Undated stories follow the dated ones.
}
