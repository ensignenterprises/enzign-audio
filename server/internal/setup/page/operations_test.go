package page

import (
	"flag"
	"fmt"
	"os"
	"regexp"
	"slices"
	"strings"
	"testing"
)

var update = flag.Bool("update", false, "rewrite web/operations.gen.js")

// The page's requests come from the contract too (ADR 0004): this writes the
// method and path of each operation it calls, as the generated server has
// them, and fails when the committed file is out of date.
func TestPageUsesTheContract(t *testing.T) {
	generated, err := os.ReadFile("../../apigen/apigen.gen.go")
	if err != nil {
		t.Fatal(err)
	}
	script, err := os.ReadFile("web/api.js")
	if err != nil {
		t.Fatal(err)
	}
	routes := map[string]string{}
	for _, m := range regexp.MustCompile(`HandleFunc\(http\.Method(\w+)\+" "\+options\.BaseURL\+"([^"]+)", wrapper\.(\w)(\w*)\)`).FindAllStringSubmatch(string(generated), -1) {
		routes[strings.ToLower(m[3])+m[4]] = fmt.Sprintf("[%q, %q]", strings.ToUpper(m[1]), m[2])
	}
	var used []string
	for _, m := range regexp.MustCompile(`call\("(\w+)"`).FindAllStringSubmatch(string(script), -1) {
		used = append(used, m[1])
	}
	slices.Sort(used)
	if used = slices.Compact(used); len(used) == 0 {
		t.Fatal("found no operations in api.js")
	}
	var out strings.Builder
	out.WriteString("// Code generated from api/public/openapi.yaml by `mise run gen`. DO NOT EDIT.\nexport const base = \"/api/v1\";\nexport const operations = {\n")
	for _, name := range used {
		if routes[name] == "" {
			t.Fatalf("api.js calls %s, which the contract doesn't have", name)
		}
		fmt.Fprintf(&out, "  %s: %s,\n", name, routes[name])
	}
	out.WriteString("};\n")
	const file = "web/operations.gen.js"
	if *update {
		if err := os.WriteFile(file, []byte(out.String()), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if committed, err := os.ReadFile(file); err != nil || string(committed) != out.String() {
		t.Fatalf("%s is out of date: run mise run gen and commit it (%v)", file, err)
	}
}

// Every icon the scripts name is in the page.
func TestPageHasItsIcons(t *testing.T) {
	html, err := os.ReadFile("web/index.html")
	if err != nil {
		t.Fatal(err)
	}
	entries, err := os.ReadDir("web")
	if err != nil {
		t.Fatal(err)
	}
	names := regexp.MustCompile(`(?:\b(?:icon|row|tool|switchRow)\(|icon: )"([a-z0-9-]+)"`)
	for _, entry := range entries {
		if !strings.HasSuffix(entry.Name(), ".js") {
			continue
		}
		script, err := os.ReadFile("web/" + entry.Name())
		if err != nil {
			t.Fatal(err)
		}
		for _, m := range names.FindAllStringSubmatch(string(script), -1) {
			if !strings.Contains(string(html), `id="i-`+m[1]+`"`) {
				t.Errorf("%s uses the icon %s, which index.html lacks", entry.Name(), m[1])
			}
		}
	}
}
