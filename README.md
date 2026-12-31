# J's Utilities

J's Utilities is a NeoForge mod for Minecraft 1.21. It adds safe archive commands for world administrators.

## Features

- Create ZIP archives from a file or folder, preserving nested paths. Compression levels 0–9 are supported.
- Optional ZIP AES-256 encryption using Zip4j; legacy ZipCrypto is not used for newly-created encrypted ZIPs.
- Extract, list, and test ZIP archives, including AES-encrypted archives.
- Extract, list, and test RAR4/RAR5 archives, including encrypted headers, password-protected entries, and multipart volumes, using SevenZip-JBinding. RAR creation is deliberately not implemented.
- Archive jobs run on a bounded worker pool, report progress, can be cancelled, and time out.

## Installation and build

Install the built JAR in the `mods` folder of a Minecraft 1.21 / NeoForge 21.0 installation. The packaged JAR contains the archive dependencies using NeoForge Jar-in-Jar; no separate library installation is required.

Build and test with JDK 21:

```sh
./gradlew test build
```

The CI workflow runs this build on pushes and pull requests and uploads the resulting mod JAR as an artifact.

## Commands

Every path is relative to the active world's dedicated `data/jsutilities/archives` directory. Absolute paths and paths that escape that directory are rejected. Operators with permission level 2 or higher can run the commands.

```text
/archive help
/archive pack zip <source> <target.zip> [--password <pw>] [--level 0-9]
/archive unpack <archive.zip|archive.rar> [target] [--password <pw>]
/archive list <archive.zip|archive.rar> [--password <pw>]
/archive test <archive.zip|archive.rar> [--password <pw>]
/archive cancel <job-id>
```

For example:

```text
/archive pack zip backups backup.zip --level 6 --password "correct horse battery staple"
/archive unpack backup.zip restored --password "correct horse battery staple"
/archive test backup.zip --password "correct horse battery staple"
```

Source and target paths are relative to `data/jsutilities/archives`; output files are not overwritten. RAR supports extraction, listing, and testing only. 7z creation and extraction commands are not exposed.

### Password privacy

The mod never writes passwords to its own logs or progress messages and clears its temporary character arrays after use. However, passwords entered as command arguments may be captured by the Minecraft server's own command logging, console history, or other server-side logging mods. Use a trusted server console and review server logging policy when handling sensitive passwords. Do not paste passwords into public chat.

## Configuration

NeoForge writes these values to `config/jsutilities-common.toml`:

| Key | Default | Purpose |
| --- | ---: | --- |
| `maxArchiveEntries` | `10000` | Maximum entries in a ZIP/RAR list, test, or extraction operation. |
| `maxUncompressedBytes` | `2147483648` | Maximum cumulative uncompressed bytes considered by list, test, and extraction. |
| `maxCompressionRatio` | `200.0` | Maximum known per-entry uncompressed/compressed ratio for ZIP/RAR; `0` disables this check. |
| `operationTimeoutMinutes` | `30` | Maximum time for an archive job before interruption. |

Limits are enforced during preflight and again while bytes are written. A low disk-space error fails the job without blocking the server tick.

## Security notes

- ZIP and RAR entries are normalized and checked against the destination root; absolute paths, drive paths, traversal entries, and existing symlink path components are rejected.
- ZIP symlink entries are rejected. Extracted files are written as regular files rather than creating links.
- Extraction uses per-entry temporary files, refuses to overwrite existing paths, and checks entry count, total output size, and compression ratio when the archive reports a packed size.
- Operations are restricted to the world's dedicated archive folder, require operator permission, run off-thread, and support cancellation and a configurable timeout.
- Passwords are arguments only; there is no brute-force or password-cracking functionality.

## Third-party components and licenses

- Zip4j 2.12.0 is distributed under Apache License 2.0. Its license and notice are included in the mod JAR under `META-INF/licenses/`.
- SevenZip-JBinding 26.06-2.4 and its native 7-Zip engine are distributed under LGPL-2.1 with the Java linking exception. Its RAR decoder is subject to the unRAR restriction: it may be used to handle/extract RAR files but must not be used to implement a RAR-compatible compressor. This project uses it only for extraction and includes the corresponding license texts in `META-INF/licenses/`.
- The project's own license remains `All Rights Reserved`; third-party dependencies remain under their respective licenses. Review the included license notices when redistributing the mod.

## Known limitations

- Archive paths are world-local and relative; arbitrary filesystem paths are intentionally unsupported.
- Existing output files are never replaced.
- ZIP AES strength is fixed at AES-256 when a password is supplied. Creating legacy ZipCrypto archives is not supported.
- RAR packing is not provided. The unRAR restriction prohibits using the RAR decoder to create RAR archives.
- This repository started as an empty NeoForge example template. It has no existing script/API integration layer, so no scripting API was added.
