---
name: cloud-dev-env
description: Cloud devbox VM environment rules
---

# Cloud Devbox VM Environment

## Java 21 & Gradle

- `/opt/jdk-21` does not exist in the cloud devbox; OpenJDK 21 lives at `/usr/lib/jvm/java-21-openjdk-amd64`.
- Pass `-Dorg.gradle.java.home=/usr/lib/jvm/java-21-openjdk-amd64` to every `./gradlew` command run from `tbs-ai-integration/` instead of editing `gradle.properties`.
- For standalone JDK tools (e.g. `javap`), invoke `/usr/lib/jvm/java-21-openjdk-amd64/bin/*`.

## Live GUI Testing (`runClient`, `DISPLAY=:99`, `Xvfb` + Mesa `llvmpipe`)

### Headless Display & Launch

- `Xvfb :99` (`1280×1024×24`, `GLX`) and Mesa software OpenGL 4.5 (`llvmpipe`) are preinstalled; no GPU or audio device is present (ALSA warnings in logs are harmless).
- From `tbs-ai-integration/`, ensure TBS is in `run/mods/` and launch `runClient` as a background daemon (or detached):
  ```bash
  cp ../thebrokenscript.jar run/mods/
  DISPLAY=:99 ./gradlew -Dorg.gradle.java.home=/usr/lib/jvm/java-21-openjdk-amd64 runClient > /tmp/mc_client.log 2>&1
  ```
- Check client liveness with `pgrep -f '[d]evlaunch'` (use this instead of `pgrep -af java`, which dumps the full classpath).

### Window Discovery, Resize & GUI Scale

- TBS rewrites the window title to `err.<o>`; locate the window by class:
  ```bash
  WIN=$(DISPLAY=:99 xdotool search --class Minecraft)
  ```
- Without a window manager, the window opens centered at `854×480` `(213, 272)`. Resize it to fill the virtual display:
  ```bash
  DISPLAY=:99 xdotool windowmove --sync "$WIN" 0 0 && DISPLAY=:99 xdotool windowsize --sync "$WIN" 1280 1024
  ```
- Set `guiScale:2` in `tbs-ai-integration/run/options.txt` (or Video Settings) so `guiScale:0` (Auto) does not choose `4` and cramp `TbsAiConfigScreen`. At `1280×1024` with `guiScale:2`, Screen space is `640×512`, so double widget coordinates for `xdotool`.

### First-Launch & World Creation Dialogs

- First launch presents Accessibility onboarding, 3 TBS notices (Photosensitivity, Content Warning, Mark101), and the Hardware Performance Notice (`llvmpipe` — toggle `Settings will be: Disabled` to set `fancyRendering=false`).
- World creation also prompts the vanilla Experimental Settings dialog due to `mod/thebrokenscript:nostalgia_gen`; Superflat loads in ~10s and `/tbsai` commands work in-world.

### Screenshots & Input

- Install `scrot` and `x11-utils` if not present (`sudo apt-get install -y scrot x11-utils`), and capture screenshots with:
  ```bash
  DISPLAY=:99 scrot -o /tmp/<name>.png
  ```
- Keyboard layout is `us`, so `DISPLAY=:99 xdotool type` emits Latin directly.
- Click using plain `DISPLAY=:99 xdotool mousemove X Y click 1` (`mousemove --sync` stalls waiting for motion when the pointer is already at `(X, Y)`).
