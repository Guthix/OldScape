Windows environment notes â€” Java and JDK setup

If you see "'java' is not recognized as an internal or external command" when launching the client, follow these steps:

1) Install a JDK (OpenJDK or Oracle JDK). Recommended: OpenJDK 17 or newer.

2) Set JAVA_HOME (system environment variable) to the JDK installation directory, e.g.:
   C:\Program Files\Java\jdk-17

3) Add the JDK bin directory to your PATH (so java and javac are found):
   - Open Control Panel â†’ System â†’ Advanced system settings â†’ Environment Variables
   - Under System variables, edit PATH and add: %JAVA_HOME%\bin
   - Or add the full path: C:\Program Files\Java\jdk-17\bin

4) Open a new cmd.exe and run:
   java -version
   javac -version
   Both commands should print version information.

5) Re-run the launcher: double-click StartClient.bat. The launcher will pause and show helpful diagnostics if something is still missing.

If you prefer PowerShell, the same steps apply â€” just ensure you open a new PowerShell after changing env vars.

---
## Server launcher modes (quick note)

- Default (double-click): `StartServer.bat` spawns a separate window to run the server. The window will automatically close when the server exits. This is the normal, non-interactive mode.

- Foreground mode (debugging): run `StartServer.bat --foreground` from a terminal to run the server in the current terminal. All logs and errors will appear immediately there, which makes debugging easier. This is opt-in and will not change the default double-click behavior.

---
## Guthix / Run-all (automatic start)

- `Guthix.bat`: starts the server, waits until port **43594** accepts TCP connections, then launches `StartClient.bat --no-wait` automatically. It is designed to be safe to double-click in Explorer and also works from PowerShell. Tracing output is written to `guthix_run.log` when `GUTHIX_TRACE` is set.

- `StartClient.bat --no-wait`: non-interactive client launch used by scripts and `Guthix.bat` (avoids Y/N prompts and waiting for interactive input).

## Smoke test

- `smoke-test.ps1`: a small PowerShell smoke test for local and CI use. Run it from the `launcher` folder:

  .\smoke-test.ps1 [-TimeoutSeconds 180]

  It starts the server in foreground, waits for the TCP port, launches the client in non-interactive mode, verifies a new `java` process started (or checks for `CLIENT_START_SENT` in launcher logs), and then shuts down the server. The script writes diagnostic logs to `server_foreground.log`, `launcher_entry.log` and `guthix_run.log` to help debugging.

## Continuous Integration

- An (optional) Windows GitHub Actions workflow can run `smoke-test.ps1` on pull requests to ensure the launcher flow remains functional. See `.github/workflows/launcher-smoke-windows.yml` for the job that runs Gradle assemble and then executes the smoke test.

---
Use foreground mode when you want to see stack traces or errors without opening log files.