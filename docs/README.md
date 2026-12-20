# WeirdX · Private display handbook

**2.0.0 · source e6b8818 · 19 December 2026** · [Build and launch](../README.md) · [Wire coverage](core.md) · [Origin and attribution](../NOTICE)

Choose a launch path before troubleshooting. The two processes share code and have different input protocols.

| Consumer | Entry point | Connection | Stop signal |
| --- | --- | --- | --- |
| SSHAutoConnect 1.1.3-SNAPSHOT and other local X11 launchers | [Standalone server](../sshautoconnect-weirdx/pom.xml) | One Unix-domain socket per display, one X11 stream per client | Parent stdin EOF when requested, or process shutdown |
| Custom parent implementing private IPC | [Helper](../helper/pom.xml) | Framed binary input and output over inherited pipes | End of input |
| Protocol adapter | [Core](../core/pom.xml) | Setup parsing and constants only | No independent server process |

The first path is the normal application integration. See the [application launcher adapter](https://github.com/kneitzel/SSHAutoConnect/blob/9513005f10892c87d80231e5c18be0123d4d073c/src/main/java/de/kneitzel/runtime/LocalX11Server.java#L174-L225) for the actual arguments and runtime selection. The display is local. SSH authentication, forwarding negotiation and remote Xauthority management belong to the client and SSH server. This repository implements a subset of X11 with explicit limits. The original JCraft top-level files and Applet instructions are historical material. Follow the [Maven build](../README.md#standalone-x11-server) for this fork.

## Tasks and contracts

| Capability | Rules | Tasks | Implementation | Operations | Verification |
| --- | --- | --- | --- | --- | --- |
| [Launch and stop a private display](server/README.md) | [SERVER](server/README.md#functional-specification) | [Procedure](server/README.md#procedure) | [Design](server/README.md#implementation) | [Recovery](server/README.md#operations) | [Tests](server/README.md#verification-by-rule) |
| [Trace a socket session](streams/README.md) | [STREAM](streams/README.md#functional-specification) | [Procedure](streams/README.md#procedure) | [Design](streams/README.md#implementation) | [Recovery](streams/README.md#operations) | [Tests](streams/README.md#verification-by-rule) |
| [Integrate the framed helper](pipes/README.md) | [PIPE](pipes/README.md#functional-specification) | [Procedure](pipes/README.md#procedure) | [Design](pipes/README.md#implementation) | [Recovery](pipes/README.md#operations) | [Tests](pipes/README.md#verification-by-rule) |
| [Select trust and retire authorizations](trust/README.md) | [TRUST](trust/README.md#functional-specification) | [Procedure](trust/README.md#procedure) | [Design](trust/README.md#implementation) | [Recovery](trust/README.md#operations) | [Tests](trust/README.md#verification-by-rule) |
| [Manage shared resources and event ordering](resources/README.md) | [RESOURCE](resources/README.md#functional-specification) | [Procedure](resources/README.md#procedure) | [Design](resources/README.md#implementation) | [Recovery](resources/README.md#operations) | [Tests](resources/README.md#verification-by-rule) |
| [Choose a shared screen or rootless presentation](windows/README.md) | [WINDOW](windows/README.md#functional-specification) | [Procedure](windows/README.md#procedure) | [Design](windows/README.md#implementation) | [Recovery](windows/README.md#operations) | [Tests](windows/README.md#verification-by-rule) |
| [Check keyboard configuration and layout](keyboard/README.md) | [KEYS](keyboard/README.md#functional-specification) | [Procedure](keyboard/README.md#procedure) | [Design](keyboard/README.md#implementation) | [Recovery](keyboard/README.md#operations) | [Tests](keyboard/README.md#verification-by-rule) |
| [Diagnose colors, font aliases and cursors](graphics/README.md) | [VISUAL](graphics/README.md#functional-specification) | [Procedure](graphics/README.md#procedure) | [Design](graphics/README.md#implementation) | [Recovery](graphics/README.md#operations) | [Tests](graphics/README.md#verification-by-rule) |

## Architecture

```mermaid
flowchart TD
  Client[Unix socket clients] --> Socket[LocalDisplayServer]
  Parent[Framed parent] --> Pipe[DisplayHelper]
  Socket --> Session[DisplaySession]
  Pipe --> Session
  Session --> Setup[Setup and XSecurity]
  Session --> Grab[ServerGrab]
  Grab --> State[DisplayState]
  State --> Policy[RestrictedRequests]
  State --> Desktop[VirtualDesktop]
  Desktop --> FX[FxScreen or RootlessScreen]
  FX --> Keys[FxKeyboard and VirtualInput]
  Keys --> Desktop
```

An accepted setup allocates a client slot on the display. Each request uses that client's byte order and sequence. Affected clients receive events, possibly before a reply. Window, resource and selection ownership outlive individual requests. Closing a client releases its resources. Closing the display ends all of its clients.

## Find the failing layer

| Symptom | First observation | Next step |
| --- | --- | --- |
| No socket exists | Did the process accept its options and authorization file? | Check [server startup](server/README.md). A keyboard marker alone does not establish a bound socket. |
| Client opens and immediately exits | Did setup return a resource base? | Check [session limits](streams/README.md) and authorization selection. A free channel and valid setup are separate conditions. |
| Focus requests work but no window appears | Is the server headless? Did the application map a window? | Compare [presentation modes](windows/README.md) and inspect the first reported protocol error. |
| A popup cannot grab input | Which trust class owns the popup? | Compare [restrictions](trust/README.md) and the [wire inventory](core.md) before attributing the failure to the window manager. |
| Only one application cannot draw | What was the first rejected operation? | Compare [resource limits](resources/README.md) and [graphics capabilities](graphics/README.md). |
| Local checks pass but forwarded programs fail | Does the login have a forwarded display? | Check SSH negotiation and authorization on the client and server. The local server cannot create the remote forwarding request. |

## Qualification boundary

A complete row denotes matching assertions for the stated case. Partial identifies an unchecked effect and missing identifies work without a direct assertion. An offline macOS JVM run on 19 December passed 57 tests (2 core, 49 helper and 6 standalone) with no skips. It used the local implementation. It did not repeat [X.Org comparison](core.md#running-the-tests), native window interaction, SSH transport or packaging. The separately exercised application fixture authenticated to the local standalone JAR, used a keyboard configuration and closed the child process. The pinned native window assertion belongs to the external UI suite and was inspected without a new graphical run. Use the detailed [conformance inventory](core.md) to check open protocol cases before relying on a particular tool or extension.

For a reproducible report record the client program and toolkit version, display mode, byte order, operation, dimensions, error code and whether a second client remained usable. Keep authorization bytes, user text, window contents and private paths out of reports.
