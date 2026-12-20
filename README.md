# WeirdX for SSHAutoConnect

This fork for SSHAutoConnect is based on version 1.0.32 of the original project.
[JCraft WeirdX](https://www.jcraft.com/weirdx/)

Version `2.0.0` changes the Java API, launcher and configuration from 1.x.
Use the [private display handbook](docs/README.md) to choose between the
[standalone socket server](docs/server/README.md) used by SSHAutoConnect
and the [framed pipe helper](docs/pipes/README.md) for a custom parent.
Both support a virtual screen or separate native JavaFX windows.
Build from the repository root with JDK 25.0.5.1 and
`./mvnw clean verify`. No local display is required.

## Maven publishing

GitHub Actions verifies pull requests and publishes snapshot versions from
`main`. For a release, merge the POM versions and push an annotated tag such as
`v2.0.0` for that commit. CI publishes the parent POM, core, helper and
standalone server JARs and attaches the native standalone images for macOS
ARM64, Linux x64 and Windows x64 to the GitHub release. The release includes a
ZIP of the exact source commit with build scripts and notices. The same source
archive is available from Maven through the parent artifact's `sources`
classifier. Run the workflow manually to build preview images before tagging.
Maven publishing uses the `GITEA_MAVEN_TOKEN` repository secret.
[Gitea Maven package registry](https://gitea.neitzel.de/konrad/-/packages?type=maven) · [Tagged release workflow](.github/workflows/release.yml)

## Standalone X11 server

The `sshautoconnect-weirdx` Maven module packages a separate launcher under
`sshautoconnect-weirdx/target/app/`. Build it from the WeirdX repository with
`./mvnw clean verify` and keep its entire platform image together. Run the
launcher with `--help` for the supported options.

The same build produces
`sshautoconnect-weirdx/target/sshautoconnect-weirdx-standalone.jar`.
This executable JAR includes the server, helper, protocol core and GPL
notices. Supply a Java 25 runtime and the platform JavaFX base and graphics
modules when launching it. SSHAutoConnect can supply these from its own app
image and run the JAR in a separate process. Distribute this JAR with the
complete corresponding source and build scripts for its revision.

Start a server with `--socket PATH --authority FILE`. The socket path must be
free and should be inside a user-only directory. The server reads the first 16-byte
`MIT-MAGIC-COOKIE-1` entry from the supplied Xauthority file. Use a fresh file
with a random cookie per display. Clients use ordinary X11 on a Unix-domain
stream. Use a socket path that matches the client's local display address
when connecting conventional X11 tools directly. The server opens no TCP port.

`--untrusted` restricts the startup cookie through the server's X11 SECURITY
policy. `--rootless` presents separate native windows, and `--headless`
serves X11 without opening local windows. A process launcher can supply
`--exit-on-stdin-eof` to tie the server's lifetime to its open input pipe.
For SSHAutoConnect, use its bundled standalone JAR when available, or point
`SSHAUTOCONNECT_WEIRDX` at a separate executable or standalone JAR.
Ship the source and build scripts for the exact revision when distributing the standalone image.

Keyboard-aware clients supply `--keyboard-config-v1 FILE` in an owner-only
session directory. Two boolean bytes select the German Apple source and German
virtual keymap. An unsigned big-endian short counts up to 256 rules. Each rule
starts with a JavaFX key name (`DataOutputStream.writeUTF`) and a modifier byte
(Shift `1`, Control `2`, Alt `4`, Meta `8`, AltGr `16`). Output type `0` is
followed by a UTF text value. Output type `1` is followed by a target key and
modifier byte. The whole file is capped at 64 KiB. After reading version one the
helper creates the adjacent `FILE.ready` marker, then starts its socket. Clients
with default settings can start older helpers through the original options.


## Private display process

This section describes the framed pipe integration and its parent adapter.
The current SSHAutoConnect application uses the socket server above.
The core module validates X11 setup. The helper packages a fixed native
launcher with its own Java runtime under `helper/target/app/`. The parent
starts one image per SSH transport with a local desktop environment allowlist
and a 64 MiB Java heap cap. X clients reach the helper through inherited
pipes. Each helper owns its window tree, pixels, focus, properties and input queues. Each authenticated client has its own byte order, request sequence
and XID base. Disconnect releases the client's pixmaps, GCs and selection
ownership. Root properties survive client disconnect.

**Private wire format.** All IPC integers are big-endian. The parent writes
the four-byte protocol identifier (0x57580002 for a virtual screen, or
0x57580003 for rootless) and a fresh 16-byte local cookie. The helper echoes
the selected identifier when ready. Each frame has a one-byte
operation (open, request, close or poll events), one-byte slot, signed four-byte length
and exactly that many payload bytes. Open carries a translated X setup.
Request carries one complete X request in the client's wire order. Close and poll have no payload. The reply is a signed four-byte length and its bytes. Zero means
no X response, minus one rejects the operation. Parent EOF ends the helper.
A poll returns complete 32-byte X events for one slot. The adapter serializes
requests and polls within each channel to preserve sequence order. A request
can also return queued events ahead of its X reply or error. Event sequences
are set when the destination's event is queued.

| Pilot budget per display | Value |
|---|---|
| Active channel slots including candidates | 8 |
| Simultaneous unverified setups | 2 |
| Request / reply frame | 64 KiB, advertised as 16,384 X11 request units |
| Work per scheduler turn | One frame per client, FIFO lock at the adapter. One in-flight request and bounded reply per client. SSH reads and writes happen outside that lock. |
| Pixmaps and GCs combined | 128 |
| Pixmap storage | 4 MiB total, checked using 64-bit multiplication before allocation |
| Window properties | 68 entries on a virtual screen or 192 in rootless mode, 4 KiB per entry. Formats 8/16/32 and replace, prepend and append modes. |
| Windows | 128 including root, 3 Mi pixels combined. Initial screen 640 × 480 logical pixels, resize range 32 × 32 to 1920 × 1080 subject to the pixel budget. |
| Atoms, fonts, cursors and colormaps | Up to 512 atom table entries, 128 combined font and cursor IDs, and 32 colormaps including the default map. |
| Input queues | Up to 256 events per client. Overflow closes that channel. |
| Trusted server grab | Up to 250 ms and 16 deferred requests per display. Up to 128 KiB of deferred replies per client. |
| Startup, partial setup/request, stalled write or helper exchange | 5 seconds each. Waiting for the first byte of the next request can remain idle. |
| Ordinary shutdown | Wait 2 seconds after closing the input pipe, then terminate and wait up to 3 seconds. |

Quotas are enforced in the adapter and the helper at their respective trust
boundaries. The SSH receive window follows consumption. A client waiting on
SSH input or output occupies one slot. Failure of the helper revokes that
display's channels. Each SSH session owns its helper and scheduler.
The OS account of the helper still governs its file and process privileges.

For the socket path see [client slots and timeouts](docs/streams/README.md).
The parent adapter's scheduling and shutdown limits are specific to its integration.

## Display and input

One logical JavaFX unit corresponds to one X pixel. The helper advertises a
24-bit TrueColor visual (0xRRGGBB), depth-24 ZPixmap with 32-bit little-endian
pixels, and depth-1 bitmaps with 32-bit row padding. Java2D rasterizes into
window and pixmap buffers. A compositor clips children to their parents and
merges damaged bounds once per frame. The FX Application Thread receives at
most one pending pixel update and copies it into a WritableImage.

The first mapped window opens the stage. Resizing the stage resizes the
virtual root and, when there is a single mapped top-level window, adjusts
that window by the same delta. A stage close delivers WM_DELETE_WINDOW to
clients supporting it or revokes the owning channel. Keyboard and mouse
events originate in the stage. Focus loss releases held input. XWarpPointer
updates virtual coordinates. The default helper starts with a virtual US keymap.
Keyboard-aware clients can select German or US independently of the local source.
Both presentation modes translate text using the current core keymap and modifier
groups. German text uses the published Mode_switch group for characters such as
`@`, `€` and `|`. A client can update the keymap using the supported core requests.
A local message identifies text that the active map cannot express. The helper
also publishes fixed-width font aliases. The core wire suite runs in both byte orders and
can compare the helper with X.Org Xvfb. See [core coverage and test commands](docs/core.md).

In rootless mode each mapped, managed InputOutput child of the virtual root
gets a JavaFX stage. Its children are painted inside that stage. The helper
uses the ICCCM `WM_TRANSIENT_FOR` hint for native ownership between windows
of the same trust class. A same-client transient marked
`_NET_WM_STATE_MODAL` is modal to its owner. Stage titles use a UTF-8
`_NET_WM_NAME` or the ICCCM `WM_NAME` STRING.

Native focus and pointer hit testing stay within the stage that receives
the input. The stage resize changes only its own X window in logical pixels,
while local Stage placement stays local. Closing a stage sends
`WM_DELETE_WINDOW` to that X window. If the client omits the protocol, the
helper destroys the selected X window. Unmapping or destroying a window hides
its native stage. The local presentation owns root window management.

Root-level override-redirect windows belonging to a managed window appear as
undecorated native JavaFX popups positioned relative to its drawable. They
follow the owner when it moves locally and close when the X client unmaps or
destroys them. Trusted clients can use asynchronous pointer and keyboard
grabs for menus. Input remains scoped to the client's own active stage and
its popups. Untrusted forwarding retains its existing input policy.
Synchronous grabs, pointer confinement, standalone popups without a
managed owner, a separate X window manager, and complete EWMH support
remain open.

The core uses java.base. The helper adds java.desktop for offscreen drawing
and the packaged JavaFX graphics modules for presentation. The native SSH/UI
qualification runs in the sibling SSHAutoConnect checkout with
`prototypes/private-x11/verify-ui.sh --rootless`. The real GTK 3 and Qt 5
clients exercise menu activation, Escape, clicking outside the menu, and
tooltip hover and dismissal at 1× and 2×.

## X11 SECURITY

Trusted clients can discover SECURITY 1.0, generate MIT-MAGIC-COOKIE-1
authorizations, subscribe to expiry and revocation, and revoke an authorization.
The helper binds trust at setup. Idle expiry starts at generation and restarts
when the last connection using the authorization closes. A revocation retires
resources immediately and rejects further requests and setup with that cookie.
An SSH client uses the parent adapter to translate its proxy cookie to the
display's configured authorization.

The untrusted policy checks supported requests before dispatch. It hides
SECURITY management, blocks changes to global input and server controls, and
protects trusted resources. The root property list is empty for untrusted
clients, and they cannot read its image. Clients authorized as untrusted can
share selections and resources with one another. Window-tree and geometry
metadata are available for interoperability. The policy currently uses a
zeroed key vector, allows only direct SendEvent to untrusted windows and
rejects device grabs. Application groups and XC-QUERY-SECURITY-1 are open.
[SECURITY specification](https://xorg.freedesktop.org/archive/X11R7.7/doc/xextproto/security.html)

## Upstream and maintenance

The [original tarball](https://deb.debian.org/debian/pool/main/w/weirdx/weirdx_1.0.32.orig.tar.gz)
has SHA-256 `ef89a49507ec9813ce942f15da95ab7c20e4391348999dba141b20391709df45`.
Commit 4c8ff76 is the first main import. Commit 58ab2ee preserves the CRLF
bytes of four legacy launcher/manifest files that Git normalized on import.
Together these commits reproduce the archive file contents. The upstream
README, INSTALL and sample configuration describe the historical product.

Debian 1.0.32-8's 01library adds property-driven Applet embedding, including
AWT display sizing and dynamic backend selection. It is not applied. Import
future upstream deltas separately, record origin/digest and affected files,
and rerun the core and SSHAutoConnect transport checks.

## License and notices

WeirdX is distributed under the [GNU General Public License, version 2 or later](COPYING).

See [file-level attribution](docs/debian-copyright), [NOTICE](NOTICE) and
[COPYING](COPYING). Keymaps, DDX, JRexec, XJS and optional socket utilities
are retained with upstream notices. No font files are shipped. Historic
Font/charset classes select JVM host fonts. The Maven wrapper is Apache
build tooling. JUnit is a test dependency. The helper image includes the matching core JAR, JavaFX base and graphics
modules, and a Java runtime. For binary delivery include COPYING, NOTICE and the full source plus
build scripts from the exact commit (`git archive <commit>`), and review any
additional packaged runtime, fonts and application dependencies.

## Legacy entry points excluded from the build

| Historical entry | Files / configuration |
|---|---|
| Standalone main, Applet, browser and executable archive | com/jcraft/weirdx/WeirdX.java, misc launch scripts and HTML, misc/weirdx.jar, META-INF |
| Display sockets, ACL changes, XDMCP and network discovery | DisplaySocket6k in WeirdX.java, Acl, XDMCP, config/props |
| Remote command and SSH launchers | com/jcraft/util/JRexec, XRexec, SSHRexec.jav, sample programs |
| Input/output bridges | CopyPaste, Property, XJSExtension, misc/xjs, jesd and jdxpc settings |
| Dynamic graphics/extension/keyboard/font loaders | Window, Extension, WeirdX, Font, DDXWindow implementations, DummySHAPE, Keymap main methods |
| In-memory socket samples and utilities | misc/msockets, misc/keymap, config and misc/config |

The project does not build, load or distribute these components in its Maven JARs.
