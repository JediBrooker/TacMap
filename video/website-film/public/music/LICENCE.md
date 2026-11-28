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

`one-cool-minute-excerpt.m4a` is only an excerpt of the original (3:13, 320 kbps MP3):
seconds 0 to 54 of the original, re-encoded as AAC at 192 kbit/s with metadata stripped.

```
ffmpeg -ss 0 -t 54 -i Loyalty_Freak_Music_-_02_-_One_Cool_Minute.mp3 -vn -map_metadata -1 -c:a aac -b:a 192k one-cool-minute-excerpt.m4a
```

The excerpt starts at the original's 0:00, so `music.offsetSeconds` in the storyboards (`storyboard-full.json`, `storyboard-teaser.json`)
(0, the kick lands right on the first frame) is also the position in the original. The track is
120 bpm exactly, and its 16 second phrases start at 0, 16, 32 and 48 s.
