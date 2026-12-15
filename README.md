# CleanFrameInPZ

[![Release](https://img.shields.io/gitea/v/release/foresle/CleanFrameInPZ?gitea_url=https%3A%2F%2Fcode.phoresl.com&color=a8d8b9&label=Release)](https://code.phoresl.com/foresle/CleanFrameInPZ/releases/latest) [![Steam subscriptions](https://img.shields.io/steam/subscriptions/3856644122?color=a7c7e7&label=Subscriptions)](https://steamcommunity.com/sharedfiles/filedetails/?id=3856644122) [![Steam update date](https://img.shields.io/steam/update-date/3856644122?color=f7b7c3&label=Update%20date)](https://steamcommunity.com/sharedfiles/filedetails/?id=3856644122) [![Project Zomboid](https://img.shields.io/badge/Project%20Zomboid-42.22%2B-fdd9a0)](https://projectzomboid.com)

A Project Zomboid mod that records gameplay to a video file without the interface.

The interface covers a large part of the screen, which gets in the way when the footage is later cut and edited into videos or kept as a long recording. Hiding the interface while playing does not help much: it is easy to forget to bring it back, miss something important and get the character killed. With the mod you play with the interface as usual, and every frame goes to the video before the interface is drawn over it.

A short overview of the mod is in the [video on YouTube](https://www.youtube.com/watch?v=u8LnBJ5KCpI).

## Installation

The mod has been tested only with the GOG release of Project Zomboid 42.22 on NixOS. The steps below are general for Linux, because the details differ between distributions. Windows support is not planned: the author does not use Windows and does not recommend it to anyone. If you get the mod working on Windows, let the author know, and the support can be added.

Install `ffmpeg` with `libx264` support from the packages of your distribution, so that the `ffmpeg` command works in a terminal. The mod runs it to encode the videos.

The mod runs as a Java agent, so the game has to be launched with the option `-javaagent:` followed by the full path to the mod's jar, with the home folder written out instead of `~`. Where the mod is installed and where the option is added depend on the store the game comes from.

### GOG

Download the archive from the [latest release](https://code.phoresl.com/foresle/CleanFrameInPZ/releases/latest) and unpack it into `~/Zomboid/mods`, so that the mod lands in `~/Zomboid/mods/CleanFrameInPZ`. The jar is then at `~/Zomboid/mods/CleanFrameInPZ/42/media/java/client/CleanFrameInPZ.jar`.

Add the `-javaagent:` option as a separate entry of the `vmArgs` list in `ProjectZomboid64.json` in the folder where the game is installed. A game update overwrites this file, so add the option again after each update.

For example, with the home folder `/home/player`, the entry is:

```
"-javaagent:/home/player/Zomboid/mods/CleanFrameInPZ/42/media/java/client/CleanFrameInPZ.jar"
```

### Steam

Subscribe to the mod on its [Steam Workshop page](https://steamcommunity.com/sharedfiles/filedetails/?id=3856644122). In the folder where Steam stores the downloaded mod, the jar is at `mods/CleanFrameInPZ/42/media/java/client/CleanFrameInPZ.jar`.

Add the `-javaagent:` option to the launch options of Project Zomboid, as [Steam Support](https://help.steampowered.com/faqs/view/7D01-D2DD-D75E-2955) describes. In the launch options, `-javaagent:` goes before `--` and any game options go after it, as described in [Startup parameters](https://pzwiki.net/wiki/Startup_Parameters) on PZwiki.

For example, with the Steam library in `~/.local/share/Steam` and the home folder `/home/player`, the launch options are:

```
-javaagent:/home/player/.local/share/Steam/steamapps/workshop/content/108600/3856644122/mods/CleanFrameInPZ/42/media/java/client/CleanFrameInPZ.jar --
```

The Steam library can be in another folder on your system, so replace the path with the one where Steam stored the mod.

### Enabling the mod

Start the game and enable the mod in the mod list of every save you want to record, because the mod records only the saves that have it in their mod list. To record on a multiplayer server, the server has to have the mod in its mod list as well.

## Usage

Set a frame rate limit in the display options of the game, because the mod does not record with an uncapped frame rate.

While a game is running and not paused, the mod records it into `~/Zomboid/Videos`. The video shows the game world with the names and speech over characters and the progress bars of actions such as eating, and without the rest of the interface. Each file is named after the time the recording started, the resolution and the frame rate, for example `20261213113005123_1280x720_24fps.mkv`. A change of the resolution or the frame rate starts a new file, and the file is closed when you quit to the main menu or to the desktop.

The video has the game sound as a separate FLAC track. The sound is the whole mix the player hears, so it includes music and the sounds of the interface. The picture and the sound are recorded into two separate files and joined into the video when the recording ends. If the game crashes or is killed before that, the two parts stay in the same folder as `.video.mkv` and `.audio.raw` files. The `.video.mkv` file plays without sound. The name of the `.audio.raw` file carries the sample rate of the sound, which `ffmpeg` needs to read it. An example command that joins the parts of `20261213195027862_1280x720_24fps` with the sound at 32000 Hz:

```fish
ffmpeg -i 20261213195027862_1280x720_24fps.video.mkv -f s16le -ar 32000 -ch_layout stereo -i 20261213195027862_1280x720_24fps.32000hz.audio.raw -map 0:v -map 1:a -c:v copy -af apad -shortest -c:a flac 20261213195027862_1280x720_24fps.mkv
```

When the game renders fewer frames per second than its frame rate limit, the mod repeats frames, so the video plays at the real speed. To keep only the frames the game rendered, which makes the video shorter, faster and silent, add `-Dclean_frame_in_pz.duplicate_frames=false` as one more launch option, the same way as `-javaagent:`.

The mod writes its messages, for example why a video has no sound, to the game log `~/Zomboid/console.txt`. Show only the messages of the mod:

```fish
grep CleanFrameInPZ ~/Zomboid/console.txt
```

How the mod takes the frames and the sound from the game is described in [CAPTURE.md](CAPTURE.md).

## Development

Development needs `uv` and JDK 25. The scripts run with the Python that `uv` provides and need no other dependencies. The tool versions in the commands below match the ones used in CI.

The Java code is compiled against stubs of the game classes in `java/stubs`, because the game's jar cannot be shipped in the repository. When a game update changes a class member that the mod uses, update its stub together with the mod.

Build the mod, passing the version to write into the built copy of `mod.info`. The jar goes to `42/media/java/client`, and the mod folder with its archive goes to `build/`:

```fish
uv run .forgejo/scripts/build.py 1.0.0
```

Because the jar is built inside the repository, the repository folder can be mounted into `~/Zomboid/mods` to test the mod in the game.

Build the Steam Workshop layout into `build/Contents` for a manual upload:

```fish
uv run .forgejo/scripts/build.py 1.0.0 --workshop
```

Check the scripts with `ruff`:

```fish
uvx ruff@0.17.6 check .
```

Check the formatting of the scripts:

```fish
uvx ruff@0.17.6 format --check .
```

Apply the formatting of the scripts:

```fish
uvx ruff@0.17.6 format .
```

Download `google-java-format`:

```fish
curl -L --create-dirs -o build/dependencies/google-java-format-2.0.0.jar https://github.com/google/google-java-format/releases/download/v2.0.0/google-java-format-2.0.0-all-deps.jar
```

Check the Java formatting:

```fish
java -jar build/dependencies/google-java-format-2.0.0.jar --aosp --dry-run --set-exit-if-changed (find java -name "*.java")
```

Apply the Java formatting:

```fish
java -jar build/dependencies/google-java-format-2.0.0.jar --aosp --replace (find java -name "*.java")
```

If the check still reports a file after formatting, run the formatter again. Long strings that it splits get their final indentation only on the second run.

## Workflow

`main` is the only long-lived branch and is always ready for a release. Every change, a typo fix included, reaches `main` through its own branch and a pull request.

A branch starts from `main` and is named by [Conventional Branch 1.1.0](https://conventionalbranch.org/) with one of the types `feature/`, `fix/` and `chore/`. When the work has a Forgejo issue, the description starts with the issue number, for example `feature/issue-3-recording-hotkey`, and the branch goes into the Reference field of the issue.

Unfinished work stays in its branch as a commit, never in `git stash`, because the stash is shared between worktrees.

A commit message is a subject in the imperative mood, starting with a capital letter, without a period at the end and at most 50 characters long, for example `Record the game world to a video`.

Before opening a pull request, rebase the branch onto `main`:

```fish
git fetch
git rebase origin/main
```

A pull request that finishes an issue has `Closes #<number>.` in its description. Commits do not carry it, because Forgejo closes the issue as soon as such a commit is pushed to any branch. The pull request is merged by fast-forward once CI passes, and its branch is deleted after the merge.

Versions follow Semantic Versioning. MAJOR grows when an update breaks the way players set up or use the mod, such as a renamed `clean_frame_in_pz.duplicate_frames` option, a moved jar or a moved videos folder. MINOR grows when a release has at least one `feature/` change, PATCH otherwise.

The version is the release tag. The `modversion` field in `42/mod.info` stays `0.0.0`, and the build writes the tag into the copy that players receive. A release is an annotated tag pushed on `main`. The first line of the tag message is the release title without the version, and the text after an empty line is its introduction. A tag made without `--annotate` has no message of its own, so the release job fails and the release has to be created by hand.

Release 1.0.0. Each `--message` becomes its own paragraph, the first one the title and the second the introduction:

```fish
git fetch
git tag --annotate 1.0.0 origin/main --message "Clean frame recording" --message "This release records the game world without the UI to a video."
git push origin 1.0.0
```

The release is then named `1.0.0 Clean frame recording`, and its description starts with the introduction.

CI then runs the checks, builds the mod and publishes the Forgejo release with the mod archive attached. The release notes come from `git-cliff`, which groups commits by the first word of their subject, as set in `cliff.toml`.

The release job needs a `FORGEJO_TOKEN` secret in the repository with the right to create releases.

The Steam Workshop item is published by hand after the release, from the release tag. Publishing needs JDK 25 for the build and `steamcmd`, which asks for the password and the Steam Guard code of the account in the terminal. SteamCMD keeps its own files and the saved login in `~/.local/share/CleanFrameInPZ/steamcmd`, apart from the Steam client. Close the Steam client before publishing, because SteamCMD signs in with the same account. Publish release 1.0.0 with the account `player`:

```fish
git switch --detach 1.0.0
uv run .forgejo/scripts/publish_workshop.py 1.0.0 --steam-login player --change-note "Clean frame recording."
```

The first publication creates a private item and writes its ID to `workshop/published_file_id.txt`. Commit the file through a pull request, so that later publications update the same item.

Steam keeps a separate description of the item for each language, and the script uploads the English and the Ukrainian descriptions together into the English one, with a horizontal rule between them. After each publication, open Edit Title & Description on the item page, cut the Ukrainian part from the English description and paste it into the Ukrainian one.

## License

The repository is licensed under the [MIT License](LICENSE), except the poster images `common/poster.png`, `poster/frame_clean.png` and `poster/frame_with_ui.png`, which contain screenshots of Project Zomboid.
