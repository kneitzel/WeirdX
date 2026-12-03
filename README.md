# WeirdX for SSHAutoConnect

This fork preserves JCraft WeirdX 1.0.32 as its upstream baseline. Development
continues on `2.0.0-SNAPSHOT`, where the Java API, launcher and configuration
may change incompatibly with 1.x. The current build provides a headless,
pipe-only X11 connection setup and roundtrip prototype. Build from the repository
root with JDK 25.0.5.1 and `./mvnw clean verify`. No local display is required.

The root Maven reactor only compiles `core/src` and `helper/src`. Core validates
and translates X11 setup. The helper owns one display identity per JVM and
handles a single Xlib client at a time. Its executable class is
`de.neitzel.weirdx.helper.DisplayHelper`. It reads its 16-byte local cookie from
inherited stdin, then a sequence of big-endian length-prefixed X11 messages.
A zero length ends one client. Each other message gets one framed response,
possibly empty. EOF shuts down the helper. The SSHAutoConnect test harness
owns the SSH transport, enforces admission and controls these pipes.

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
