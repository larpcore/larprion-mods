# Larprion Mods

Downloadable modding tools for games running in [Larprion / Orion Emu](https://github.com/larpcore/larprion).

Tools are kept out of the APK so the app stays small. Orion fetches the catalog from this repository and downloads only the tools a game needs.

## Catalog

The app reads:

```
https://raw.githubusercontent.com/larpcore/larprion-mods/main/catalog.json
```

`catalog.json` lists every published tool, its compatible game, and its downloadable archive. Each archive is hosted as a GitHub Release asset and verified by size and SHA-256 before use.

## Repository layout

```
catalog.json                  Published catalog read by Orion
schema/catalog.schema.json    JSON Schema for the catalog
tools/<tool-id>/tool.json     Source metadata for each tool
tools/<tool-id>/payload/      Files packed into the tool archive (optional)
scripts/validate_catalog.py   Local/CI validation
```

## Adding a tool

1. Create `tools/<tool-id>/tool.json` following the schema and existing entries.
2. Package the tool as a `.zip` (or `.tzst`) and upload it to a GitHub Release tagged `<tool-id>-v<version>`, e.g.:

   ```
   https://github.com/larpcore/larprion-mods/releases/download/tr2013-tr-reboot-mod-tools-v1.0.0/tr2013-tr-reboot-mod-tools-1.0.0.zip
   ```

3. Compute the file size and hash:

   ```sh
   stat -c%s <archive>
   sha256sum <archive>
   ```

4. Add the entry to `catalog.json` with the release URL, size, and SHA-256.
5. Run `python3 scripts/validate_catalog.py` and commit.

## Security rules

- Only `https://` URLs are accepted.
- Every asset must include a positive `size` and a 64-character lowercase `sha256`.
- Do not put credentials, tokens, or private game files in this repository.
- Only distribute tools you have the right to redistribute.

## Tool package rules

- Use a single top-level folder inside the archive, or set `"strip_root": true` in the install block.
- Do not include absolute paths or `..` path segments.
- Keep archives small and focused on one tool/game.
- Tool executables are expected to run inside the game's Wine container.
