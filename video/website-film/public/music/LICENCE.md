# Soundtrack licence

- Title: One Cool Minute
- Artist: Loyalty Freak Music
- Album: MINIMAL AMBIENT BOUNCE (2017)
- Track page: https://freemusicarchive.org/music/Loyalty_Freak_Music/MINIMAL_AMBIENT_BOUNCE/Loyalty_Freak_Music_-_MINIMAL_AMBIENT_BOUNCE_-_02_One_Cool_Minute/
- File: https://files.freemusicarchive.org/storage-freemusicarchive-org/music/Music_for_Video/Loyalty_Freak_Music/MINIMAL_AMBIENT_BOUNCE/Loyalty_Freak_Music_-_02_-_One_Cool_Minute.mp3
- Licence: CC0 1.0 Universal (public domain dedication), as stated on the track page.
  https://creativecommons.org/publicdomain/zero/1.0/
- Downloaded: 2026-11-28

## What is committed here

Only excerpts of the original (3:13, 320 kbps MP3), each re-encoded as AAC at 192 kbit/s with metadata
stripped. Both start at the original's 0:00 and end on a 16 s phrase boundary.

| file | used by | range of the original |
|---|---|---|
| `one-cool-minute-excerpt.m4a` | teaser (`storyboard-teaser.json`) | 0 to 54 s |
| `one-cool-minute-full.m4a` | full demo (`storyboard-full.json`) | 0 to 128 s (the cut is 124.5 s, so this covers it plus 2 s and ends on the phrase at 128) |

```
ffmpeg -ss 0 -t 54 -i Loyalty_Freak_Music_-_02_-_One_Cool_Minute.mp3 -vn -map_metadata -1 -c:a aac -b:a 192k one-cool-minute-excerpt.m4a
ffmpeg -ss 0 -t 128 -i Loyalty_Freak_Music_-_02_-_One_Cool_Minute.mp3 -vn -map_metadata -1 -c:a aac -b:a 192k one-cool-minute-full.m4a
```

The excerpts start at the original's 0:00, so `music.offsetSeconds` in each storyboard (0, the kick lands
right on the first frame) is also the position in the original. The track is 120 bpm exactly, and its
16 second phrases start at 0, 16, 32, 48 s and so on. The film fades the music out itself (Film.tsx), the
files aren't faded.
