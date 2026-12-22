package voiceclean

import "testing"

func BenchmarkAnalyze(b *testing.B) {
	audio := stretches(tape{hum: 0.01, noise: 0.01, waver: 0.012, seconds: 60}.record())
	for b.Loop() {
		Analyze(audio)
	}
}

func BenchmarkCorrectSection(b *testing.B) {
	audio := tape{hum: 0.01, noise: 0.01, waver: 0.012, seconds: 60}.record()
	warble := findWarble(stretches(audio))
	for b.Loop() {
		level(highPass(warble.correct(audio[:Before+10*Rate+After])), 0.1)
	}
}
