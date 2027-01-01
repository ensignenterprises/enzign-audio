"""Makes a synthetic library for store screenshots: tones, invented titles and original text."""

import pathlib
import random
import subprocess

ALBUMS = [
    ("Harbor Lights", "The Paper Lanterns", ["Slow Tide", "Harbor Lights", "Rope and Salt", "Ferry at Dusk",
                                             "Lighthouse Keeper", "Low Water", "Home by Morning"]),
    ("Northern Fields", "Alder & Wren", ["First Frost", "Barley Moon", "The Long Hedge", "Crow Road", "Thaw"]),
    ("Glass Garden", "Mira Solano", ["Greenhouse", "Petal by Petal", "Rain on the Roof", "Seedlings", "After the Storm"]),
    ("Night Trains", "Copper Sky", ["Platform Nine", "Sleeper Car", "Signal Lamps", "Last Stop", "Dawn Express"]),
    ("Quiet Machines", "Halcyon Drive", ["Warm Circuits", "Idle Hands", "Clockwork Rain", "Standby", "Soft Reset"]),
    ("Paper Moons", "Juniper Vale", ["Folded Stars", "Paper Moons", "Ink and Water", "Origami", "Lullaby in Blue"]),
]
AUDIOBOOKS = [
    ("The Clockmaker's Island", "Eleanor Marsh", ["The Letter", "A Boat at Midnight", "The Island", "Brass and Bone",
                                                  "The Silent Bell", "What the Tide Left", "The Workshop", "Home"]),
    ("A Winter in the Orchard", "Tobias Fenn", ["Snowfall", "The Ladder", "Old Trees", "The Visitor", "Blossom"]),
    ("Tales from the Lamplit Road", "Eleanor Marsh", ["The Innkeeper", "Three Travelers", "The Stone Bridge", "Lantern Song"]),
    ("The Cartographer's Daughter", "Imogen Hale", ["Blank Paper", "The Coast", "Inland", "The Missing River", "True North"]),
]
EBOOKS = [
    ("The Lighthouse Garden", "Imogen Hale"), ("Letters from the Valley", "Tobias Fenn"),
    ("The Cartographer's Daughter", "Imogen Hale"), ("Small Hours", "Mira Solano"),
    ("The Orchard Almanac", "Tobias Fenn"), ("A Field Guide to Clouds", "Wren Alder"),
    ("The Last Ferry", "Eleanor Marsh"),
]
CHAPTERS = ["The Path Down", "Seeds in Salt", "A Visitor from the Mainland", "The Storm Glass", "Lamplight", "Spring Tide"]
PARAGRAPHS = [
    "The garden began as a dare. Nobody grew roses on the rock, the harbormaster said, because the wind took everything "
    "that was not bolted down, and the salt took whatever the wind forgot.",
    "So Ada carried the soil up herself, one bucket at a time, two hundred and twelve steps from the landing to the foot "
    "of the tower. By the end of the first week she knew every step by its sound.",
    "In the evenings she lit the lamp and sat beneath it with her notebook. She wrote down the weather, the ships and the "
    "height of the beans, in that order, because the weather decided the other two.",
    "It was a small life, her sister wrote from the city, and Ada turned the letter over and over, looking for the unkind "
    "part. There was none. It was a small life. It fit her like a good coat.",
    "On the first warm morning of the year a green shoot stood up between the stones. She knelt beside it for a long "
    "time, saying nothing, while the gulls went round and round above the light.",
    "Then she climbed the stairs, opened the logbook to a clean page, and wrote a single line beneath the date: "
    "something has decided to stay.",
]


def ffmpeg(*args, text=None):
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin" if text is None else "-y", "-y", *args],
                   check=True, input=text, text=True)


def tone(path, seconds, seed):
    """Three notes that swell and fade, so the song's wave has loud and quiet parts."""
    pick = random.Random(seed)
    base = pick.choice([196, 220, 247, 262])
    slow, quick = pick.uniform(17, 29), pick.uniform(3, 7)
    swell = f"(0.15+0.85*abs(sin(t/{slow:.2f})))*(0.55+0.45*sin(t*{quick:.2f}))*min(1,t/6)*min(1,({seconds}-t)/9)"
    notes = "+".join(f"sin(2*PI*{base * ratio:.1f}*t)" for ratio in (1, 1.25, 1.5))
    ffmpeg("-f", "lavfi", "-i", f"aevalsrc='0.16*({notes})*{swell}':s=16000:d={seconds}", "-c:a", "pcm_s16le", str(path))


def make(target):
    target = pathlib.Path(target)
    music, spoken, books = (target / name for name in ("music", "spoken", "books"))
    for folder in (music, spoken, books):
        folder.mkdir(parents=True, exist_ok=True)
    sounds = []
    for seed, seconds in enumerate((174, 203, 221, 247, 192)):
        sounds.append(target / f"tone-{seed}.wav")
        tone(sounds[-1], seconds, seed)
    for a, (album, artist, songs) in enumerate(ALBUMS):
        folder = music / artist / album
        folder.mkdir(parents=True, exist_ok=True)
        for number, song in enumerate(songs, 1):
            tags = {"title": song, "artist": artist, "album_artist": artist, "album": album, "track": f"{number}/{len(songs)}"}
            ffmpeg("-i", str(sounds[(a + number) % len(sounds)]), "-c:a", "aac", "-b:a", "64k",
                   *(part for key, value in tags.items() for part in ("-metadata", f"{key}={value}")),
                   str(folder / f"{number:02} {song}.m4a"))
    for title, author, chapters in AUDIOBOOKS:
        folder = spoken / title
        folder.mkdir(parents=True, exist_ok=True)
        meta, start = [";FFMETADATA1", f"title={title}", f"album={title}", f"artist={author}", f"album_artist={author}"], 0
        for number, chapter in enumerate(chapters, 1):
            end = start + (7 + (number * 5) % 6) * 60 + (number * 17) % 60
            meta += ["[CHAPTER]", "TIMEBASE=1/1", f"START={start}", f"END={end}", f"title={number}. {chapter}"]
            start = end
        ffmpeg("-stream_loop", "-1", "-i", str(sounds[0]), "-f", "ffmetadata", "-i", "pipe:0", "-map", "0:a",
               "-map_metadata", "1", "-map_chapters", "1", "-t", str(start), "-c:a", "aac", "-b:a", "24k", "-f", "ipod",
               str(folder / f"{title}.m4b"), text="\n".join(meta) + "\n")
    for title, author in EBOOKS:
        text = [title, f"by {author}", ""]
        for number, chapter in enumerate(CHAPTERS, 1):
            text += [f"Chapter {number}. {chapter}", ""] + [line for p in PARAGRAPHS for line in (p, "")]
        (books / f"{title}.txt").write_text("\n".join(text), encoding="utf-8")
    for sound in sounds:
        sound.unlink()
