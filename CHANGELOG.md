# Changelog

## 1.1.0 - 2026-12-31

- Replaced the NeoForge example template identity with J's Utilities.
- Added ZIP packing with selectable compression levels and optional AES-256 encryption.
- Added ZIP and RAR4/RAR5 extraction, listing, and integrity testing.
- Added world-root path restrictions, traversal/symlink protections, configurable zip-bomb limits, bounded asynchronous jobs, progress, cancellation, and timeouts.
- Added JUnit tests and CI artifact uploads.
- Bundled third-party licenses and documented the RAR creation/licensing limitation.

## 2.0.0 - 2026-12-31

- Removed ZIP/RAR archive commands, services, configuration, tests, dependencies, and bundled archive notices.
- Replaced archive functionality with a Lua runtime addon for J's Computers virtual PCs, including syntax validation, editor tokenization, machine-budgeted execution, and a restricted host API.
- Added required J's Computers and J's Core dependencies and aligned the build to Minecraft 1.21.1 / NeoForge 21.1.248.
- Bundled Cobalt 0.9.9 with NeoForge Jar-in-Jar and added the applicable third-party license texts.
