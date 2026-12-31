# J's Utilities

J's Utilities is a Lua language addon for [J's Computers](https://www.curseforge.com/minecraft/mc-mods/js-computers). It adds `.lua` programs to the virtual PCs' editor, compiler, file handling, and program runner through J's Computers' public language API.

## Requirements

- Minecraft 1.21.1
- NeoForge 21.1.248 or newer in the 21.1 line
- J's Computers 0.6.9a through the 0.6.x line
- J's Core 0.6.9a through the 0.6.x line

Install all three mods in the `mods` folder. J's Utilities is an addon and will not load without J's Computers and J's Core.

## Lua on virtual PCs

Write a `.lua` file in a computer's editor and run it like any other program. The addon uses Cobalt 0.9.9, checks syntax in the editor, highlights Lua tokens, and runs Lua source directly under the machine's instruction budget.

```lua
print("Tick", computer.tick())
print("Day", computer.day())
print("Time", computer.day_time())
print("Memory limit", computer.memory_limit())
```

`print(...)` sends one tab-separated line to the machine output, capped at 2,048 characters. The `computer` table exposes `tick()`, `day()`, `day_time()`, and `memory_limit()`.

### Restrictions and limits

Lua chunks are limited to 65,536 source characters. The VM yields when it reaches the instructions allocated to the process and resumes on a later machine tick. File and operating-system access, package loading, debug access, garbage-collector control, and dynamic code loading are disabled. The standard `string`, `table`, `math`, and `coroutine` libraries are not installed.

The VM's initial memory requirement is estimated from a baseline, source length, and command-line arguments and checked against the machine's memory quota. This is an estimate, not a hard cap on every allocation.

Cobalt does not serialize an unfinished Lua stack. If a world is saved while a chunk is running, that process stops on reload rather than replaying host-visible effects such as `print`.

## Build and test

Build with JDK 21:

```sh
./gradlew test build
```

The build compiles against the J's Computers and J's Core release jars from CurseForge but does not bundle either mod. Cobalt is included in the built jar using NeoForge Jar-in-Jar. The CI workflow builds the mod and uploads the resulting jar as an artifact.

## Licenses

J's Utilities' original code remains All Rights Reserved. The Lua implementation adapted from J's Computers is LGPL-3.0-only; Cobalt is MIT-licensed. Copies of the LGPL/GPL and MIT license texts and attribution are included under `META-INF/licenses/` in the mod jar.
