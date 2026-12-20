# Launch and stop a private display

[Handbook](../README.md) · [Trace a socket session](../streams/README.md)

## Procedure
<!-- doc: id=server.use kind=task audience=user,developer -->
<!-- relates: SERVER-01 SERVER-02 SERVER-03 -->

If SSHAutoConnect manages the display, point its launcher setting to the standalone executable or matching standalone JAR. Let the app own the session directory. Do not select the pipe helper.

For a separate supervisor, prepare a short, private directory with an unused socket path and a dedicated Xauthority file. The file must contain the intended 16-byte MIT-MAGIC-COOKIE-1 record. The following example assumes the executable path and session directory are already set and the authority file exists.

```sh
"$launcher" --socket "$session/X" --authority "$session/auth" \
  --headless --untrusted --exit-on-stdin-eof
```

Keep the input stream open while the server is needed. A conventional X client needs a display address resolving to the actual socket and access to matching authorization. The arbitrary path in the example assumes an adapter. Omit `--headless` to present windows.

## Functional specification

| ID | Starting state and action | Observable result |
| --- | --- | --- |
| SERVER-01 | Connect with a wrong cookie, then start a correctly authorized client. | The first connection receives rejection and EOF. The second completes a focus request. |
| SERVER-02 | Close monitored stdin with an authenticated client attached. | The client receives EOF and the socket path disappears. |
| SERVER-03 | Start with an authority containing several records for different displays. | The first matching 16-byte cookie is selected regardless of address and display number. |

## Implementation
<!-- doc: id=server.design kind=implementation audience=developer -->
<!-- relates: SERVER-01 SERVER-02 SERVER-03 -->

[Main 30-63](../../sshautoconnect-weirdx/src/main/java/de/neitzel/weirdx/server/Main.java#L30-L63) requires both path arguments, selects visibility and startup trust, and clears its cookie buffer on exit. [Main 73-92](../../sshautoconnect-weirdx/src/main/java/de/neitzel/weirdx/server/Main.java#L73-L92) uses the first matching authorization type of the required size without selecting by address or display number. [LocalDisplayServer 95-125](../../helper/src/main/java/de/neitzel/weirdx/helper/LocalDisplayServer.java#L95-L125) loads optional keyboard data, binds the Unix socket and installs shutdown handling. No TCP listener is created here.

## Operations
<!-- doc: id=server.ops kind=troubleshooting audience=operator,developer -->
<!-- relates: SERVER-01 SERVER-02 SERVER-03 -->

Check an occupied path before starting another instance. Use a fresh directory rather than unlinking a running server's socket. If the process exits immediately, check stdin lifetime and the authority file. After a normal monitored shutdown expect connected streams to close and the socket to disappear. The supervisor still owns the authority, keyboard file and directory. Check for leftovers after an abrupt termination.

## Verification by rule

| Rule | Source | Check and remaining work |
| --- | --- | --- |
| SERVER-01 | [LocalDisplayServer 162-190](../../helper/src/main/java/de/neitzel/weirdx/helper/LocalDisplayServer.java#L162-L190) | [StandaloneSocketTest 40-47](../../sshautoconnect-weirdx/src/test/java/de/neitzel/weirdx/server/StandaloneSocketTest.java#L40-L47) · Complete |
| SERVER-02 | [LocalDisplayServer 109-120](../../helper/src/main/java/de/neitzel/weirdx/helper/LocalDisplayServer.java#L109-L120) | [StandaloneSocketTest 109-115](../../sshautoconnect-weirdx/src/test/java/de/neitzel/weirdx/server/StandaloneSocketTest.java#L109-L115) · Complete |
| SERVER-03 | [Main 73-92](../../sshautoconnect-weirdx/src/main/java/de/neitzel/weirdx/server/Main.java#L73-L92) | **Complete** · [selectsFirstValidCookieRegardlessOfAddressAndDisplay](../../sshautoconnect-weirdx/src/test/java/de/neitzel/weirdx/server/StandaloneSocketTest.java) (6d04fc9, macOS ARM64, OpenJDK 25.0.5.1) · The server skipped both invalid prefixes and selected only the first valid record in each order. Four independent connections verified setup, a focus round trip on success and EOF on rejection. |

[Return to the handbook](../README.md)
