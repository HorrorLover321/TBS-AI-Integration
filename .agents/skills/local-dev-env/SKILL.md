---
name: local-dev-env
description: Local desktop environment rules
---

# Local Desktop Development Environment

## Java 21 & Gradle

- System `/usr/bin/java` is Java 25. `tbs-ai-integration/gradle.properties` already pins `org.gradle.java.home=/opt/jdk-21`, so run `./gradlew` from `tbs-ai-integration/` without overriding `java.home`.
- For standalone JDK tools (e.g. `javap`), invoke `java21` or `/opt/jdk-21/bin/*`.

## Live GUI Testing (`runClient`, `DISPLAY=:0`, Xwayland)

### Launch & Process Check

From `tbs-ai-integration/`:

```bash
cp ../thebrokenscript.jar run/mods/
setsid nohup ./gradlew runClient > /tmp/mc_client.log 2>&1 &
```

- Run detached (`setsid nohup ... &`) so a foreground shell timeout cannot SIGTERM the client.
- Check client liveness with `pgrep -f '[d]evlaunch'` (use this instead of `pgrep -af java`, which dumps the full classpath).

### Window Discovery, Focus & Coordinates

- TBS rewrites the window title to `err.<o>`; locate the window by class:
  ```bash
  WIN=$(xdotool search --class Minecraft)
  ```
- Activate the window first (`xdotool windowactivate "$WIN"` or Alt+Tab) so clicks do not land in overlapping windows.
- Display is fullscreen `1920×1080` at `(0,0)`. Read `tbs-ai-integration/run/options.txt` before clicking: with `guiScale:2`, Minecraft Screen space is `960×540`, so double widget coordinates for `xdotool`.

### Screenshots & Keyboard Input

- Capture screenshots with `spectacle -b -o /tmp/<name>.png` (`import -window` can return stale frames after UI actions).
- The active keyboard layout is Russian, so `xdotool type` emits Cyrillic. For Latin text, copy with `wl-copy` and paste via `xdotool key ctrl+v`.
