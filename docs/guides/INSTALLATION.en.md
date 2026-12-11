# Install AXION ENGINE

!!! warning "Development build"
    No version is published for players yet. What follows installs a **development build**, published with every change of
    the code: it may change, and worlds are not guaranteed from one version to the next.

## What you need

| | |
|---|---|
| Minecraft | **1.20.1** |
| Forge | **47.x** (developed and tested with 47.4.23) |
| Java | **17**, as Forge 1.20.1 requires |
| Sides | **client and server**, with the same file |

AXION embeds its native engine (Rust): there is no other mod to add and no library to install separately. On Windows, the
library uses `VCRUNTIME140.dll`, which Java for Windows brings with it.

## Platforms

| Platform | In the published JAR | Note |
|---|---|---|
| Windows x86-64 | yes | |
| Linux x86-64 | yes | built on Ubuntu 22.04 (glibc 2.35): an older distribution may refuse it |
| macOS Apple Silicon (aarch64) | yes | |
| macOS Intel (x86-64) | yes | |
| Linux ARM64 | **no** | best effort, not published yet |
| Other | no | AXION stays inactive, the game works |

On an unsupported platform, or if the library does not load, AXION disables itself and says so in the log and in
`/axion status`; the game stays playable.

## Get the JAR

The latest development build, no account needed:

```text
https://maven.eriniumlab.com/api/maven/latest/file/snapshots/dev/axion/axion?extension=jar
```

To develop an addon, there is nothing to download by hand: the [addon template](addons/premier-addon.md) brings AXION in
through Gradle.

## Install

1. Install Minecraft 1.20.1 with Forge 47.
2. Put AXION's JAR in the `mods/` folder of the client — and of the server, to play together.
3. Add the addons the same way: a mod that brings content to AXION goes **on both sides**.
4. Start the game and, in a world, type `/axion status` (needs operator level 2: a creative world with commands, or a
   server where you are an operator). The first line must say `AXION ENGINE — actif` (active), then
   `runtime natif : prêt` (native runtime ready). AXION's messages are in French.

## Files AXION writes

| Path (in the game folder) | Content |
|---|---|
| `config/axion-common.toml`, `config/axion-client.toml` or `config/axion-server.toml` | the options, written with comments at first start ([Configuration](CONFIGURATION.md)) |
| `config/axion-server-overrides.toml` | the server administrator's overrides |
| `axion/native/<hash>/` | the native library, extracted from the JAR (else in the system temporary folder) |
| `axion/cache/` | compiled models; it can be deleted, it is rebuilt |

## Update

Replace the JAR **on both sides** with the same file, with compatible addons. An addon that requires an API version AXION
does not have does not load its content, and says so ([Versions](addons/versions.md)).

## When it does not work

- `/axion status` gives the cause when AXION is inactive, and the number of models ready or refused.
- `logs/latest.log` holds every refusal, with the mod and the file.
- `/axion diag dump` writes a local diagnostic archive, without world or player data: nothing is sent.
