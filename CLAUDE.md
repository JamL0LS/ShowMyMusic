# Show My Music

A Minecraft mod for Fabric and NeoForge, 1.21.1 to 26.4. The README covers what it does, how to build it and how the code is laid out.

## Testing

- `./gradlew --offline --parallel --max-workers=4 build` builds every version and runs the self-tests.
- `python3 tools/test.py --all` plays every version in the real game and saves screenshots in `build/test-report/`. Look at the screenshots too, not only the pass or fail.
- `python3 tools/test.py fabric-26.4 --live Last.fm NAME` checks one version with a real profile. Ask the owner which profile to use.
- Only use superflat worlds.
- Never touch `versions/*/run/`. Those are the owner's own worlds and settings.

## Releasing

The owner doesn't want many small releases in a row. Collect fixes and features under the README's `(not released yet)` version and push them to `main`. Only suggest a release once several have built up, or when the owner asks.

1. Set `mod_version` in `gradle.properties` and add a changelog section to the README. For a release, remove `(not released yet)` from its heading (`tools/release.py` refuses until then) and update the example jar name.
2. Build, run the full game test, then commit and push to `main`.
3. `python3 tools/release.py` shows what would go to CurseForge. It refuses if a test is missing or a jar changed after its test.
4. Show the owner the results and that list, and ask. Only add `--upload` after they say yes to that release. A yes for one release doesn't cover the next.

The CurseForge token is saved as a network secret for `minecraft.curseforge.com`. The network adds it by itself, so never ask for it in chat or put it in a file.

The tool only uploads files. The owner pastes the CurseForge description page in themselves.

## Working with the owner

- Use plain, simple English.
- Send jars inside a zip.
- Check that a fix works before you apply it everywhere.
