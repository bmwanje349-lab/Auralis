"""Makes a small library of invented songs, with tags, covers and one set of synced lyrics, for the screenshot run."""
import os
import subprocess
import sys

out = sys.argv[1]
os.makedirs(out, exist_ok=True)

ALBUMS = [
    ("Golden Hour", "Nova Reyes", "Pop", 2025, ("0xff8a3d", "0x7a2e8e"),
     ["Sunlit Streets", "Paper Planes Home", "Slow Summer"]),
    ("Night Drive", "The Lanterns", "Electronic", 2024, ("0x12b5cf", "0x241a6b"),
     ["Neon Rain", "Last Exit", "Quiet Engines"]),
    ("Lakeside", "Amina Kato", "Afrobeat", 2026, ("0x2fbf71", "0x0b4f6c"),
     ["Morning on the Water", "Dance With Me", "Kampala Skies"]),
    ("Velvet Room", "Juno Park", "Jazz", 2023, ("0xf5356e", "0x3b0f45"),
     ["Half Past Blue", "Soft Landing"]),
    ("Open Road", "Nova Reyes", "Rock", 2022, ("0xffc247", "0xb0322a"),
     ["Mile Markers", "Windows Down"]),
]

LYRICS = "\n".join(f"[00:{s:02d}.00]{line}" for s, line in [
    (0, "The city wakes in amber light"), (4, "We leave the window open wide"),
    (8, "A radio from down the lane"), (12, "Is playing summer once again"),
    (16, "So walk with me on sunlit streets"), (20, "Where every corner knows the beat"),
    (24, "No hurry now, the day is long"), (28, "We carry nothing but a song"),
    (32, "And when the evening paints the sky"), (36, "We watch the golden hour go by"),
])


def run(*args):
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *args], check=True)


number = 0
for index, (album, artist, genre, year, colours, songs) in enumerate(ALBUMS):
    cover = os.path.join("/tmp", f"cover{index}.jpg")
    run("-f", "lavfi", "-i",
        f"gradients=s=700x700:c0={colours[0]}:c1={colours[1]}:x0=60:y0=40:x1=660:y1=680:d=1",
        "-vf", f"drawbox=x=90+{index * 40}:y=400:w=520-{index * 60}:h=26:color=white@0.75:t=fill,"
               f"drawbox=x=90:y=460:w=260+{index * 50}:h=14:color=white@0.45:t=fill",
        "-frames:v", "1", cover)
    for track, title in enumerate(songs, 1):
        number += 1
        base = 110 + number * 17
        wave = (f"aevalsrc=0.45*sin(2*PI*{base}*t)*(0.25+0.75*abs(sin(t*{0.09 + number * 0.011:.3f})*sin(t*2.9)))"
                f"+0.18*(random(0)-0.5)*(0.2+abs(sin(t*0.17+{number})))"
                f"|0.45*sin(2*PI*{base * 1.5:.1f}*t)*(0.25+0.75*abs(sin(t*0.13+1)))"
                f":d={96 + number * 7}:s=44100")
        flac = number == 1
        path = os.path.join(out, f"{number:02d} {title}.{'flac' if flac else 'mp3'}")
        tags = ["-metadata", f"title={title}", "-metadata", f"artist={artist}", "-metadata", f"album={album}",
                "-metadata", f"genre={genre}", "-metadata", f"date={year}", "-metadata", f"track={track}"]
        if flac:
            run("-f", "lavfi", "-i", wave, "-i", cover, "-map", "0:a", "-map", "1:v", "-c:v", "mjpeg",
                "-disposition:v", "attached_pic", "-c:a", "flac", *tags, "-metadata", f"LYRICS={LYRICS}", path)
        else:
            run("-f", "lavfi", "-i", wave, "-i", cover, "-map", "0:a", "-map", "1:v", "-c:v", "copy",
                "-disposition:v", "attached_pic", "-id3v2_version", "3", "-c:a", "libmp3lame", "-b:a", "160k", *tags, path)
print(number, "songs written to", out)
