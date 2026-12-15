Real responses from public Stremio addons, captured once for `AddonDtoParityTest`, which decodes
each with the old Moshi DTOs and the kotlinx.serialization ones and checks they agree. Catalogs are
cut to their first 20 entries, or 5 for the Cinemeta series catalog, whose entries carry every
episode. No account, token or configured addon URL is involved: these are the addons' public
default endpoints.

- `manifest/`: Cinemeta, OpenSubtitles v3, Torrentio, Comet (ElfHosted), Kitsu
- `meta/`: Cinemeta series tt0903747 and movie tt0111161, Kitsu anime kitsu:1376
- `catalog/`: Cinemeta movie and series `top`, Kitsu `kitsu-anime-trending`
- `subtitles/`: OpenSubtitles v3 for movie tt0111161

Stream responses live in `../streams/` (see `scripts/stream_fixtures.py`).
