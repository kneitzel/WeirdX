# WeirdX for SSHAutoConnect

This fork preserves JCraft WeirdX 1.0.32 as its upstream baseline. Development
continues on `2.0.0-SNAPSHOT`, where the Java API, launcher and configuration
may change incompatibly with 1.x. The current build provides a headless,
pipe-only X11 connection setup and roundtrip prototype. Build from the repository
root with JDK 25.0.5.1 and `./mvnw clean verify`. No local display is required.

## Private display process

The core module validates X11 setup. The helper packages a fixed native
launcher with its own Java runtime under `helper/target/app/`. The parent
starts one image per SSH transport with an empty environment and a 32 MiB
Java heap cap. The helper reads and writes only inherited pipes. It maintains
one root window, focus, selection table, root properties and pixmap table per
process. Each authenticated client has its own byte order, request sequence
and XID base. Disconnect releases the client's pixmaps, GCs and selection
ownership. Root properties survive client disconnect.

**Private wire format.** All IPC integers are big-endian. The parent writes
the four-byte protocol identifier 0x57580001 and a fresh 16-byte local
cookie. The helper echoes the identifier when ready. Each frame has a one-byte
operation (open, request or close), one-byte slot, signed four-byte length
and exactly that many payload bytes. Open carries a translated X setup.
Request carries one complete X request in the client's wire order. Close has
no payload. The reply is a signed four-byte length and its bytes. Zero means
no X response, minus one rejects the operation. Parent EOF ends the helper.
This version drains the reply to each request before the next IPC transaction.
Unsolicited X events will require an extension to the pipe contract.

| Pilot budget per display | Value |
|---|---|
| Active channel slots including candidates | 8 |
| Simultaneous unverified setups | 2 |
| Request / reply frame | 64 KiB, advertised as 16,384 X11 request units |
| Work per scheduler turn | One frame per client, FIFO lock at the adapter. One in-flight request and bounded reply per client. SSH reads and writes happen outside that lock. |
| Pixmaps and GCs combined | 128 |
| Pixmap storage | 4 MiB total, checked using 64-bit multiplication before allocation |
| Root properties | 68 predefined atoms, 4 KiB per atom, 272 KiB total. Format 8, replace mode. |
| Selections / windows | 68 predefined selections, one root window |
| Startup, partial setup/request, stalled write or helper exchange | 5 seconds each. Waiting for the first byte of the next request can remain idle. |
| Ordinary shutdown | Wait 2 seconds after closing the input pipe, then terminate and wait up to 3 seconds. |

Quotas are enforced in the adapter and the helper at their respective trust
boundaries. The SSH receive window follows consumption. A client waiting on
SSH input or output occupies one slot. Failure of the helper revokes that
display's channels. Each SSH session owns its helper and scheduler.
The OS account of the helper still governs its file and process privileges.

Both modules currently use java.base alone. The parent pins JavaFX graphics
27.0.1.1 for the planned renderer. The reference AWT backend, old launcher
and historical JAR are outside the reactor. Desktop rendering and general
X11 server support are subsequent milestones. See [coverage](docs/core.md).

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

## Source and notices

See [file-level attribution](docs/debian-copyright), [NOTICE](NOTICE) and
[COPYING](COPYING). Keymaps, DDX, JRexec, XJS and optional socket utilities
are retained with upstream notices. No font files are shipped. Historic
Font/charset classes select JVM host fonts. The Maven wrapper is Apache
build tooling. JUnit is a test dependency. The helper needs only the matching
core JAR. For binary delivery include COPYING, NOTICE and the full source plus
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
