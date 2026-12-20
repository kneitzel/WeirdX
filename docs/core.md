# X11 core conformance inventory

[Product handbook](README.md) · [Socket sessions](streams/README.md) · [Pipe integration](pipes/README.md) · [Trust policy](trust/README.md)

The inventory applies to the private JavaFX helper and its wire dispatcher. The
archived upstream dispatcher under `com/jcraft/weirdx` is outside the runtime.
The normative source is the [X11 protocol](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html),
including its [wire encodings](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#protocol_encoding).
The displays have bounded authentication, transport, resource and event queues.
This inventory records partial coverage. General X11 core conformance remains open.

## Running the tests

`./mvnw clean verify` runs the WeirdX cases in both byte orders. On Linux with
JDK 25, `Xvfb` on PATH and X.Org core fonts (`xfonts-base` on Debian/Ubuntu), run `./scripts/verify-core-reference.sh` to execute
the same wire cases in both byte orders on the helper and an isolated X.Org
instance. For an existing isolated server, use
`./mvnw -Dx11.reference.socket=/tmp/.X11-unix/XN clean verify`.
The harness reads server-selected IDs and visual information from setup, uses
server byte order for image payloads, and compares resource relationships and
timestamp ordering where relevant. It exercises two authenticated channels on
the same helper and both client wire orders. The packaged helper UI qualification
lives in SSHAutoConnect under `prototypes/private-x11/verify-ui.sh`.

| ID | Executable case |
|---|---|
| A | `SetupTest#checksSetup` |
| B | `CoreWireTest#setupAndRequestSequences` |
| P | `CoreWireTest#propertyTransactions` |
| C | `CoreWireTest#selectionRoutingAndDestroy` |
| W | `CoreWireTest#windowTreeAndFocus` |
| R | `CoreWireTest#pixmapPlanesAndRasterFunctions` |
| I | `CoreWireTest#deviceMappingAndDiscovery` |
| L | `CoreWireTest#sequenceWrapAndResourceRetirement` |
| S | `CoreWireTest#stackingAndSaveSet` |
| F | `CoreWireTest#fontsAndTrueColor` |
| E | `CoreWireTest#syntheticEventLayouts` |
| M | `CoreWireTest#windowRedirects` |
| G | `CoreWireTest#rasterFunctionsAndClipping` |
| N | `CoreWireTest#typedResourceErrors` |
| V | `CoreWireTest#bitmapCursorLifecycle` |
| G1 | `CoreWireTest#boundedServerGrab` |
| A1 | `CoreWireTest#generatedAuthorizationsRestrictAndRevokeClients` (private policy) |
| H | `DisplayHelperTest` |
| UI | SSHAutoConnect `IsolationTest` via `verify-ui.sh`; an application trace exercises a subset of the listed operation |
| RP | SSHAutoConnect `IsolationTest#rootlessPopups` via `verify-ui.sh --rootless`; GTK and Qt run over trusted SSH X11 forwarding |

## Setup and connection lifetime

| Norm | Helper behavior and state | Tests | Open cases |
|---|---|---|---|
| [Connection Initiation](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#connection_initiation) | `Setup.authorize` and `DisplayHelper`; authenticate MIT-MAGIC-COOKIE-1, negotiate X11 11.0, allocate independent XID base and maintain per-slot byte order | A, B, H | Setup failure/continuation reply variants, authentication methods beyond the private cookie and multi-screen metadata |
| [Connection success data](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#connection_initiation) | One root, one 24-bit TrueColor visual, depth-1 bitmap pixmaps, 32-bit padded image scanlines, keycodes and resource limits | B, R, I, F | Alternate depths/visual renditions and maximum advertised sizes under resource quotas |
| [Requests](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#Requests) and [Errors](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#Errors) | `DisplayHelper` increments per slot, `DisplayState` packs sequence and major opcode, `VirtualDesktop` fixes the event sequence at enqueue | B, P, L | Full validation and precedence for each opcode, all event ordering under interleaved requests |
| [Connection Close](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#Connection_Close) | `VirtualDesktop.release` and `DisplayState.release` remove slot-owned resources, selection ownership and masks, and restore save-set windows | C, L, S, H | Retained resources and complete end-of-last-client reset semantics. The helper keeps shared display state for its lifetime, including root properties |

## Requests

Handlers and state abbreviations are `D` for `DisplayState`, `W` for
`VirtualDesktop`, `E` for `CoreEvents`, `R` for `Raster`, `I` for
`VirtualInput`, and `T` for `TrueColor`. The wire column lists the normative
reply and request-specific errors, followed by principal event numbers.
BadLength and policy/implementation failures are tracked separately. Cascading
effects may also produce input, focus or exposure events. A dash in the
handler column means the dispatcher currently returns BadRequest; a dash in
the tests column means the behavior has no executable case listed here.

| Opcode | Norm | Handler and state | Reply / errors / events | Tests | Open cases |
|---:|---|---|---|---|---|
| 1 | [CreateWindow](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CreateWindow) | W: create, masks, borders, InputOnly | — / Alloc, Colormap, Cursor, IDChoice, Match, Pixmap, Value, Window / 16 | W, S | Pixmap backgrounds and borders, inheritance and all visual/attribute validity cases |
| 2 | [ChangeWindowAttributes](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ChangeWindowAttributes) | W: per-client mask, colors, colormap, redirect and propagation bits | — / Access, Colormap, Cursor, Match, Pixmap, Value, Window / 32 | P, W, S, M | Full pixmap and cursor attributes, gravity, backing store and mask constraints |
| 3 | [GetWindowAttributes](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetWindowAttributes) | W: class, map state, bit gravity, masks and colormap | Reply / Window / — | M, F, N | Backing metadata, win-gravity and all class cases |
| 4 | [DestroyWindow](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:DestroyWindow) | W: recursive removal, unmap and input/selection cleanup | — / Window / 9,10,17,18,29 | W, C | Ordering across nested destruction and all visibility/focus transitions |
| 5 | [DestroySubwindows](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:DestroySubwindows) | W: remove children | — / Window / 17,18 | W | Ordering with nested descendants and generated input events |
| 6 | [ChangeSaveSet](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ChangeSaveSet) | W: add/remove foreign windows and restore on close | — / Match, Value, Window / — | S | Full mixed ownership ancestor chain, remapping and redirect ordering |
| 7 | [ReparentWindow](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ReparentWindow) | W: validate tree, move and restack with notifications | — / Match, Window / 18,19,20,21 | W, S | Border coordinate combinations, redirect and visibility after reparent |
| 8 | [MapWindow](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:MapWindow) | W: map, redirect and expose | — / Window / 12,15,19,20 | W, S, M | Visibility/occlusion and all background/backing-store combinations |
| 9 | [MapSubwindows](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:MapSubwindows) | W: map children | — / Window / 12,15,19,20 | S, M | Batch stacking/redirect and exposure ordering |
| 10 | [UnmapWindow](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:UnmapWindow) | W: unmap and revert focus | — / Window / 9,10,12,15,18 | W | Sibling exposure/visibility under occlusion, crossing details |
| 11 | [UnmapSubwindows](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:UnmapSubwindows) | W: unmap children | — / Window / 10,12,15,18 | M | Batch exposure and crossing/visibility behavior |
| 12 | [ConfigureWindow](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ConfigureWindow) | W: move, resize, stacking modes, redirects | — / Match, Value, Window / 12,15,22,24,25,23 | S, M | Win/bit gravity, exact visibility areas and all border/sibling constraints |
| 13 | [CirculateWindow](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CirculateWindow) | W: restack overlapping siblings or redirect | — / Value, Window / 12,15,26,27 | S | Exposure, visibility and all nested overlap cases |
| 14 | [GetGeometry](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetGeometry) | D/W: geometry for windows and pixmaps | Reply / Drawable / — | B, R | InputOnly/border combinations and all malformed lengths |
| 15 | [QueryTree](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:QueryTree) | W: parent and bottom-to-top children | Reply / Window / — | B, W, S | Nested and InputOnly ordering cases |
| 16 | [InternAtom](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:InternAtom) | W: predefined and bounded dynamic atoms | Reply / Alloc, Value / — | P, C | Full valid name space under helper quotas |
| 17 | [GetAtomName](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetAtomName) | W: atom name and padding | Reply / Atom / — | N | Successful long names and padding cases |
| 18 | [ChangeProperty](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ChangeProperty) | D: replace, prepend, append, 8/16/32-bit canonical storage and mode-specific entry budget | — / Alloc, Atom, Match, Value, Window / 28 | P, RP | All format/order combinations, quota and invalid-mode matrix |
| 19 | [DeleteProperty](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:DeleteProperty) | D: delete and issue notification only if present | — / Atom, Window / 28 | P | Repeated deletion and all bad atom cases |
| 20 | [GetProperty](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetProperty) | D: typed slices and optional delete | Reply / Atom, Value, Window / 28 | P | All offset and type-mismatch boundary combinations |
| 21 | [ListProperties](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ListProperties) | D: list property atoms | Reply / Window / — | P | Large lists at quota and stale window error paths |
| 22 | [SetSelectionOwner](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SetSelectionOwner) | D: owner, modular timestamp, clear previous owner | — / Atom, Window / 29 | C | Stale and future times, time wrap and same-client ownership changes |
| 23 | [GetSelectionOwner](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetSelectionOwner) | D: lookup and cleanup on destruction/disconnect | Reply / Atom / — | C, L | Owner life cycle on root and retained resources |
| 24 | [ConvertSelection](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ConvertSelection) | D: route conversion or ownerless failure | — / Atom, Window / 30,31 | C | Timestamp edge cases and diverse target/property combinations |
| 25 | [SendEvent](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SendEvent) | W/E: local routing, propagation, core event endian conversion | — / Value, Window / 2–34 | C, E | Exhaustive payload/propagation cases, extension events unsupported |
| 26 | [GrabPointer](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GrabPointer) | W: trusted asynchronous grab scoped to the client's active native window group | Reply / Cursor, Value, Window / 7,8 | RP | Viewport grabs, confinement, freeze and grab crossing notifications |
| 27 | [UngrabPointer](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:UngrabPointer) | W: release an owned rootless grab with timestamp validation | — / — / 7,8 | RP | Crossing notifications and exhaustive time-boundary tests |
| 28 | [GrabButton](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GrabButton) | W: compatibility no-op | — / Access, Cursor, Value, Window / — | UI | Passive grab, conflict/validation, cursor confinement and activation |
| 29 | [UngrabButton](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:UngrabButton) | W: compatibility no-op | — / Value, Window / — | UI | Release passive grabs by button/modifier and validate input |
| 30 | [ChangeActivePointerGrab](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ChangeActivePointerGrab) | W: replace the mask and cursor of an owned rootless grab | — / Cursor, Value / — | — | Dedicated cursor and mask replacement tests |
| 31 | [GrabKeyboard](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GrabKeyboard) | W: trusted asynchronous grab scoped to the client's active native window group | Reply / Value, Window / 9,10 | RP | Viewport grabs, freeze and grab focus notifications |
| 32 | [UngrabKeyboard](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:UngrabKeyboard) | W: release an owned rootless grab with timestamp validation | — / — / 9,10 | RP | Grab focus notifications and exhaustive time-boundary tests |
| 33 | [GrabKey](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GrabKey) | — | — / Access, Value, Window / — | — | Passive key grabs, conflict rules and activation |
| 34 | [UngrabKey](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:UngrabKey) | — | — / Value, Window / — | — | Release key/modifier grabs |
| 35 | [AllowEvents](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:AllowEvents) | — | — / Value / — | — | Async/sync/replay transition on frozen devices |
| 36 | [GrabServer](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GrabServer) | D: bounded trusted grab on this display | — / — / — | G1 | The grab expires after 250 ms, and peer queues are bounded for liveness |
| 37 | [UngrabServer](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:UngrabServer) | D: resumes deferred requests for the holder | — / — / — | G1 | Standard servers may hold grabs indefinitely |
| 38 | [QueryPointer](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:QueryPointer) | W/I: virtual position, child and modifier state | Reply / Window / — | UI | Pointer mask under native enter/leave and grab conditions |
| 39 | [GetMotionEvents](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetMotionEvents) | — | Reply / Window / — | — | Motion sample history and time-range filtering |
| 40 | [TranslateCoordinates](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:TranslateCoordinates) | W: hierarchy-relative coordinates and child hit | Reply / Window / — | — | Borders, clipping and mapped-state edge cases |
| 41 | [WarpPointer](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:WarpPointer) | W: virtual pointer movement and source rectangle | — / Window / 6,7,8 | UI | Grab confinement, scroll/crossing interactions and exact boundary rules |
| 42 | [SetInputFocus](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SetInputFocus) | D: focus, timestamp, viewable validation and revert | — / Match, Value, Window / 9,10,11 | W | Complete ancestor/PointerRoot notifications, grab modes and timestamp cases |
| 43 | [GetInputFocus](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetInputFocus) | D: current focus and revert | Reply / — / — | B, W | PointerRoot and None resolution under native focus and grabs |
| 44 | [QueryKeymap](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:QueryKeymap) | W/I: key-down bitmap | Reply / — / — | I | Physical key state coverage for held modifiers and focus transitions |
| 45 | [OpenFont](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:OpenFont) | W: bounded fixed aliases and cursor font | — / Alloc, IDChoice, Name / — | F, N, UI | Full XLFD font resolution, encodings, substitution and metrics |
| 46 | [CloseFont](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CloseFont) | W: free font XID | — / Font / — | F | Font references retained by GCs and dependent rendering |
| 47 | [QueryFont](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:QueryFont) | W: fixed-font metrics | Reply / Font / — | F | Font properties, full character/encoding range, per-glyph bearings |
| 48 | [QueryTextExtents](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:QueryTextExtents) | W: fixed-font extents | Reply / Font / — | F | Signed bearings and per-glyph metrics across encodings and GC font references |
| 49 | [ListFonts](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ListFonts) | W: wildcard fixed-name listing | Reply / — / — | F | Full font search path, catalog and wildcard/encoding cases |
| 50 | [ListFontsWithInfo](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ListFontsWithInfo) | W: list fixed font info and terminating reply | Reply / — / — | — | Full font metadata, reply count hints and terminator sequencing assertions |
| 51 | [SetFontPath](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SetFontPath) | — | — / Value / — | — | Changing filesystem font paths is unavailable by design, including virtual path reset |
| 52 | [GetFontPath](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetFontPath) | W: empty font path | Reply / — / — | — | Virtual path management and configurable font sources |
| 53 | [CreatePixmap](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CreatePixmap) | D/W: bounded depth 1/24 buffers | — / Alloc, Drawable, IDChoice, Value / — | R, L | Other advertised depths would require matching formats, allocation boundary cases |
| 54 | [FreePixmap](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:FreePixmap) | D/W: release pixmap ID and storage | — / Pixmap / — | L, N | Reference lifetime for pixmaps held by GC or window attributes |
| 55 | [CreateGC](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CreateGC) | D/W/R: create GC with implemented attributes | — / Alloc, Drawable, Font, IDChoice, Match, Pixmap, Value / — | R | Unimplemented GC fields, resource references and validation/atomicity |
| 56 | [ChangeGC](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ChangeGC) | W/R: change implemented GC attributes | — / Alloc, Font, GContext, Match, Pixmap, Value / — | G | Cap/join, tile/stipple, dash/fill/subwindow rules and validation |
| 57 | [CopyGC](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CopyGC) | W/R: copy implemented GC attributes and clip | — / Alloc, GContext, Match, Value / — | R | Full GC state, retained resources and matching content for each field |
| 58 | [SetDashes](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SetDashes) | — | — / Alloc, GContext, Value / — | — | Dash lists and offsets |
| 59 | [SetClipRectangles](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SetClipRectangles) | W/R: rectangle clip and origin | — / Alloc, GContext, Match, Value / — | G | Ordering constraints, bitmaps and empty-region/pixel boundary cases |
| 60 | [FreeGC](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:FreeGC) | D/W: free GC | — / GContext / — | N | Success and release of mask/font/pixmap references |
| 61 | [ClearArea](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ClearArea) | W: clear background rectangle and optional Expose | — / Match, Value, Window / 12 | UI | Pixmap/parent-relative backgrounds and occluded exposure regions |
| 62 | [CopyArea](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CopyArea) | W/R: snapshot copy, mask, clipping and exposure | — / Drawable, GContext, Match / 13,14 | G | Exact missing regions, subwindow modes and GC/window clipping |
| 63 | [CopyPlane](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CopyPlane) | W/R: selected plane to foreground/background with GC raster function | — / Drawable, GContext, Match, Value / 13,14 | R | Exact missing regions and all format/error combinations |
| 64 | [PolyPoint](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:PolyPoint) | W/R: points and relative coordinates | — / Drawable, GContext, Match, Value / — | — | Duplicate points with non-idempotent ops, clipping and exact endpoint rules |
| 65 | [PolyLine](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:PolyLine) | W/R: polylines and relative coordinates | — / Drawable, GContext, Match, Value / — | — | Exact X11 zero-width strokes, joins, caps and dashes |
| 66 | [PolySegment](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:PolySegment) | W/R: segments | — / Drawable, GContext, Match / — | — | Exact X11 endpoints, cap style and dash semantics |
| 67 | [PolyRectangle](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:PolyRectangle) | W/R: rectangle outlines | — / Drawable, GContext, Match / — | — | Corner overlap and X11 zero-width outline rules |
| 68 | [PolyArc](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:PolyArc) | W/R: arc outlines | — / Drawable, GContext, Match / — | — | Precise X11 ellipse discretization, dash and cap semantics |
| 69 | [FillPoly](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:FillPoly) | W/R: polygon fill | — / Drawable, GContext, Match, Value / — | — | Fill-rule, hints, degenerate edges and stipple/tile semantics |
| 70 | [PolyFillRectangle](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:PolyFillRectangle) | W/R: rectangle fill | — / Drawable, GContext, Match / — | G, UI | Repeated overlapping rectangles for all functions and fill styles |
| 71 | [PolyFillArc](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:PolyFillArc) | W/R: filled arcs | — / Drawable, GContext, Match / — | — | Chord/pie mode, ellipse boundaries, and tile/stipple |
| 72 | [PutImage](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:PutImage) | D/W/R: XYBitmap, XYPixmap and ZPixmap decoding under GC | — / Drawable, GContext, Match, Value / — | R | Nonzero left-pad combinations, all planes/orders and target clipping |
| 73 | [GetImage](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetImage) | D/W: ZPixmap and XYPixmap with selected planes | Reply / Drawable, Match, Value / — | R | Window borders/occlusion, inferiors and source rectangle corner cases |
| 74 | [PolyText8](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:PolyText8) | W/R: fixed 8-bit PolyText drawing | — / Drawable, Font, GContext, Match / — | UI | Glyph-accurate metrics, per-item font switching and pixel-level behavior |
| 75 | [PolyText16](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:PolyText16) | W/R: fixed 16-bit PolyText drawing | — / Drawable, Font, GContext, Match / — | — | Full two-byte encoding, text items, per-item fonts and glyph rules |
| 76 | [ImageText8](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ImageText8) | W/R: opaque 8-bit ImageText drawing | — / Drawable, GContext, Match / — | UI | Font bearings, GC function exceptions and text rectangle edge cases |
| 77 | [ImageText16](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ImageText16) | W/R: opaque 16-bit ImageText drawing | — / Drawable, GContext, Match / — | — | Two-byte glyphs, bearings, GC function exceptions and clipping cases |
| 78 | [CreateColormap](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CreateColormap) | W/T: one read-only TrueColor visual | — / Alloc, IDChoice, Match, Value, Window / — | F | Other visual classes and their allocation semantics, exact association rules |
| 79 | [FreeColormap](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:FreeColormap) | W/T: remove map and update affected windows | — / Colormap / 32 | F | Fallback and notification order for multiple installed maps |
| 80 | [CopyColormapAndFree](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CopyColormapAndFree) | W/T: copy immutable table to new map and keep source XID | — / Alloc, Colormap, IDChoice / — | — | Writable cell ownership transfer on other visuals; direct test |
| 81 | [InstallColormap](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:InstallColormap) | W/T: install one map and notify | — / Colormap / 32 | F | Multiple installed maps and all notification/ownership cases |
| 82 | [UninstallColormap](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:UninstallColormap) | W/T: restore default map on uninstall | — / Colormap / 32 | — | Full installed-map priority rules and notification tests |
| 83 | [ListInstalledColormaps](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ListInstalledColormaps) | W/T: report installed map | Reply / Window / — | F | Multiple installed maps and errors on invalid windows |
| 84 | [AllocColor](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:AllocColor) | W/T: quantize to 8 bits per RGB component | Reply / Alloc, Colormap / — | — | Full component rounding/allocation comparison and mutable visuals |
| 85 | [AllocNamedColor](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:AllocNamedColor) | W/T: allocate from local RGB name table | Reply / Alloc, Colormap, Name / — | F | Full name lookup/case/spacing variations and failure matrix |
| 86 | [AllocColorCells](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:AllocColorCells) | W/T: validate and report Alloc on immutable visual | Reply / Alloc, Colormap, Value / — | — | Writable cells unavailable, failure cases need direct tests |
| 87 | [AllocColorPlanes](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:AllocColorPlanes) | W/T: validate and report Alloc on immutable visual | Reply / Alloc, Colormap, Value / — | — | Writable planes unavailable, contiguous allocation and failure tests |
| 88 | [FreeColors](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:FreeColors) | W/T: no writable allocation to release | — / Access, Colormap, Value / — | — | Per-client cell refcounts/masks for writable visuals and tests |
| 89 | [StoreColors](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:StoreColors) | W/T: Access for attempted writes to immutable cells | — / Access, Colormap, Value / — | — | Writable colormap changes and precise Value/Access cases |
| 90 | [StoreNamedColor](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:StoreNamedColor) | W/T: Access for writing a known named color | — / Access, Colormap, Name, Value / — | — | Writable colormap changes and exact flags/pixel/name error precedence |
| 91 | [QueryColors](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:QueryColors) | W/T: retrieve TrueColor RGB components | Reply / Colormap, Value / — | F | Successful readback over multiple pixels and invalid masks/values |
| 92 | [LookupColor](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:LookupColor) | W/T: lookup local RGB name and derive screen approximation | Reply / Colormap, Name / — | F | Name variants and quantization for more colors |
| 93 | [CreateCursor](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CreateCursor) | W: copied bitmap and optional mask in the FX scene | — / Alloc, IDChoice, Match, Pixmap / — | V | Oversize transform and asynchronous display verification across platforms |
| 94 | [CreateGlyphCursor](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:CreateGlyphCursor) | W: virtual cursor XID | — / Alloc, Font, IDChoice, Value / — | UI | Glyph and mask validation and native cursor rendering |
| 95 | [FreeCursor](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:FreeCursor) | W: drop virtual cursor XID | — / Cursor / — | N, V, UI | Hold/release through active grabs |
| 96 | [RecolorCursor](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:RecolorCursor) | W: update bitmap colors | — / Cursor / — | V | Glyph colors and visible pixel assertion |
| 97 | [QueryBestSize](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:QueryBestSize) | W: bounded cursor size and software tile/stipple dimensions | Reply / Drawable, Match, Value / — | V | Larger platform-dependent native cursor dimensions |
| 98 | [QueryExtension](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:QueryExtension) | D: advertise SECURITY to trusted clients | Reply / — / — | I, A1 | Other extensions absent, malformed padding cases |
| 99 | [ListExtensions](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ListExtensions) | D: list SECURITY for trusted clients, empty for untrusted | Reply / — / — | I, A1 | Other extensions absent |
| 100 | [ChangeKeyboardMapping](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ChangeKeyboardMapping) | W/I: change bounded keysym map and broadcast | — / Alloc, Value / 34 | I | All width/resizing and MappingNotify sequences |
| 101 | [GetKeyboardMapping](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetKeyboardMapping) | W/I: get current virtual keysyms | Reply / Value / — | I | All range errors and mapping widths |
| 102 | [ChangeKeyboardControl](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ChangeKeyboardControl) | — | — / Match, Value / — | — | Virtual keyboard repeat, LEDs and bell controls |
| 103 | [GetKeyboardControl](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetKeyboardControl) | — | Reply / — / — | — | Report virtual keyboard controls and repeat map |
| 104 | [Bell](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:Bell) | — | — / Value / — | — | Bell volume semantics, with no host audio side effects |
| 105 | [ChangePointerControl](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ChangePointerControl) | — | — / Value / — | — | Virtual pointer acceleration and threshold |
| 106 | [GetPointerControl](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetPointerControl) | — | Reply / — / — | — | Report virtual pointer controls |
| 107 | [SetScreenSaver](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SetScreenSaver) | — | — / Value / — | — | Virtual screen-saver state; native screen control unavailable by design |
| 108 | [GetScreenSaver](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetScreenSaver) | — | Reply / — / — | — | Report virtual screen-saver state |
| 109 | [ChangeHosts](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ChangeHosts) | — | — / Access, Value / — | — | Host ACL mutation unavailable by design; ingress uses authenticated channels |
| 110 | [ListHosts](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ListHosts) | — | Reply / — / — | — | No host ACL; no compatibility reply reflecting fixed policy yet |
| 111 | [SetAccessControl](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SetAccessControl) | — | — / Access, Value / — | — | Changing access control unavailable by design |
| 112 | [SetCloseDownMode](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SetCloseDownMode) | — | — / Value / — | L | Fixed DestroyAll cleanup; RetainTemporary/RetainPermanent unavailable |
| 113 | [KillClient](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:KillClient) | — | — / Value / — | — | Forced disconnect/resource destruction by XID unavailable by design |
| 114 | [RotateProperties](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:RotateProperties) | D: rotate atom values and emit PropertyNotify for each | — / Atom, Match, Window / 28 | P | Multi-rotation/time and full undefined-property matrix |
| 115 | [ForceScreenSaver](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:ForceScreenSaver) | — | — / Value / — | — | Force virtual blank/reset; native screen control unavailable by design |
| 116 | [SetPointerMapping](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SetPointerMapping) | W/I: update virtual button map | Reply / Value / 34 | — | Busy with held buttons and multiple sizes; direct status/mapping tests |
| 117 | [GetPointerMapping](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetPointerMapping) | W/I: report virtual button map | Reply / — / — | I | Extended button counts and disabled mappings after remap |
| 118 | [SetModifierMapping](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:SetModifierMapping) | W/I: update virtual modifier matrix | Reply / Alloc, Value / 34 | — | Busy with held keys, failed mappings and multiple codes per modifier |
| 119 | [GetModifierMapping](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:GetModifierMapping) | W/I: report virtual modifier matrix | Reply / — / — | I | Full behavior after modifier remapping |
| 127 | [NoOperation](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#requests:NoOperation) | D: consume no-op and advance per-client sequence | — / — / — | L | Maximum valid request length and overflow of negotiated bounds |

Opcodes 120–126 are reserved. Opcode 127 is `NoOperation`.

## Events

`CoreEvents` handles synthetic delivery through `SendEvent` independently
of how the helper generates its own events. Test E checks the wire code and
defined multibyte fields for each event in both directions. The table covers
server generation separately. Codes 0 and 1 designate errors and replies.

| Code | Norm | Generation and state | Generation tests | Open cases |
|---:|---|---|---|---|
| 2 | [KeyPress][event-2] | FX key and current input focus | UI | Focus propagation and autorepeat under grabs |
| 3 | [KeyRelease][event-3] | FX key, held-key target and focus loss | UI | Replay/freeze and complete focus transitions |
| 4 | [ButtonPress][event-4] | FX click/scroll with button map and held state | UI | Automatic pointer grab, propagation and complete modifier combinations |
| 5 | [ButtonRelease][event-5] | FX release/scroll with held state | UI | Automatic grab release and remapping while held |
| 6 | [MotionNotify][event-6] | FX move and virtual warp | UI | Motion hints, confinement and per-button motion delivery cases |
| 7 | [EnterNotify][event-7] | Pointer window change | UI | Full ancestry/detail, grab and focus flags |
| 8 | [LeaveNotify][event-8] | Previous pointer window | UI | Full ancestry/detail, grab and focus flags |
| 9 | [FocusIn][event-9] | Virtual focus changes | W | Ancestor chains, special targets and grab modes |
| 10 | [FocusOut][event-10] | Virtual focus changes and revert | W | Ancestor chains, special targets and grab modes |
| 11 | [KeymapNotify][event-11] | Synthetic bitmap only | — | Generate after eligible FocusIn and EnterNotify |
| 12 | [Expose][event-12] | Map, clear and resize damage | UI | Exact clipped damage, count and backing-store behavior |
| 13 | [GraphicsExposure][event-13] | Bounding rectangle of missing source pixels | — | Disjoint rectangles, count and occlusion |
| 14 | [NoExposure][event-14] | Copy with enabled exposures and no missing source pixels | R, G | Clip and visibility combinations |
| 15 | [VisibilityNotify][event-15] | Synthetic delivery only | — | Generate from window visibility and stacking |
| 16 | [CreateNotify][event-16] | Parent’s substructure mask | W | Attribute/gravity variants |
| 17 | [DestroyNotify][event-17] | Window and parent notifications | W | Nested order and multiple watchers |
| 18 | [UnmapNotify][event-18] | Window and parent notifications | W, M | Gravity detail and visibility transitions |
| 19 | [MapNotify][event-19] | Window and parent notifications | W, M | Override/redirect combinations and complete ordering |
| 20 | [MapRequest][event-20] | Parent’s substructure redirect owner | M | MapSubwindows and override paths need direct coverage |
| 21 | [ReparentNotify][event-21] | Window, previous and new parents | W | Border, mapping and cascading exposure order |
| 22 | [ConfigureNotify][event-22] | Window/parent geometry and next sibling | S, UI | Border, override, send ordering and native resize variants |
| 23 | [ConfigureRequest][event-23] | Parent’s substructure redirect owner | M | All value masks and sibling relations |
| 24 | [GravityNotify][event-24] | Synthetic delivery only | — | Generate when parent resize moves children |
| 25 | [ResizeRequest][event-25] | Resize redirect owner on target window | M | Full redirect precedence and size-change tests |
| 26 | [CirculateNotify][event-26] | Window/parent restacking | S | Nested overlap, count and ordering of consequent events |
| 27 | [CirculateRequest][event-27] | Parent’s redirect owner | — | Both directions and no-overlap path |
| 28 | [PropertyNotify][event-28] | Change, rotate, explicit delete and get-with-delete | P | All formats, timestamps, duplicate/stale windows |
| 29 | [SelectionClear][event-29] | Previous owner on replacement | C | Repeated claims and stale/current-time ordering |
| 30 | [SelectionRequest][event-30] | Owner of requested selection | C | Target/property variations and timestamp edge cases |
| 31 | [SelectionNotify][event-31] | Ownerless failure; client supplies success via SendEvent | C | Multiple conversions and requested time variants |
| 32 | [ColormapNotify][event-32] | Map install/free and window assignment | F | Free/uninstall sequences and other visual classes |
| 33 | [ClientMessage][event-33] | Stage close sends WM_DELETE_WINDOW; SendEvent forwards payload | E | Direct stage-close delivery assertion |
| 34 | [MappingNotify][event-34] | Broadcast from virtual keyboard/button/modifier mappings | I | Pointer/modifier remap and Busy paths |

## Errors

[Protocol errors](https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#Errors)
carry a per-client sequence and major/minor request opcode. Some cases also
carry the offending ID or value. A passing case below proves the named
condition. Error precedence and all offending-value fields remain open
unless checked in the named case.

| Code | Norm | Example trigger or case | Tests | Open cases |
|---:|---|---|---|---|
| 1 | [Request][error-Request] | Reserved opcode 120 | N | Error priority and reserved versus unsupported request behavior |
| 2 | [Value][error-Value] | Invalid property/mapping fields | P | Full enum, boolean, range and value-mask validation |
| 3 | [Window][error-Window] | GetWindowAttributes for an unallocated XID | N | Validation across all window arguments and special IDs |
| 4 | [Pixmap][error-Pixmap] | Free an unknown pixmap XID | N | Pixmap references in GC/window attributes and cursor requests |
| 5 | [Atom][error-Atom] | GetAtomName for an unknown atom | N | Atom checks across property, selection and event requests |
| 6 | [Cursor][error-Cursor] | Free an unknown virtual cursor XID | N | Cursor allocation, attached lifetime and grab validation |
| 7 | [Font][error-Font] | Query a closed font XID | F | GC font lifetime and font checks on cursor/text paths |
| 8 | [Match][error-Match] | Mismatched property type and focus on an unviewable window | P, W | Drawable/GC/visual mismatch and all redirect/grab conditions |
| 9 | [Drawable][error-Drawable] | GetGeometry for drawable zero or retired pixmap | B, L | InputOnly drawables, source/destination precedence |
| 10 | [Access][error-Access] | Exclusive event-mask ownership | M | Grab conflicts, colormap ownership and restricted server controls |
| 11 | [Alloc][error-Alloc] | Exceed bounded storage or request writable TrueColor cells | — | Wire checks for individual quotas and all offered resource classes |
| 12 | [Colormap][error-Colormap] | Query a freed colormap | F | Copy/install error paths and visual matching |
| 13 | [GContext][error-GContext] | Free an unknown GC | N | Error paths for copy/change/free and every drawing request |
| 14 | [IDChoice][error-IDChoice] | Allocate an XID from a different client base | L | Reuse/duplicate cases across all resource classes |
| 15 | [Name][error-Name] | Unknown OpenFont name | N | Error coverage for valid identifiers with unmatched names |
| 16 | [Length][error-Length] | Fixed-size QueryTree has trailing words | B, P | Length rules for each variable-length request and precedence |
| 17 | [Implementation][error-Implementation] | No path deliberately emits this error | — | Policy for requests with an unavailable implementation and direct wire coverage |

## X.Org Test Suite

The independent [XTS source tree](https://gitlab.freedesktop.org/xorg/test/xts)
at `6cf94400a09abecd6b86e4eb6441741acecd51f6` builds with Meson and Ninja on
Linux arm64 against an isolated Xvfb. The test targets
`xts5/Xproto/pChangeProperty`, `xts5/Xproto/pCopyPlane` and
`xts5/Xproto/pGetImage` were compiled with the generated `xts5/tetexec.cfg`. Each binary passed its three
cases against Xvfb, for nine passes in total. Their clauses are relevant to property modes, selected image planes and
drawable bounds. `pSetSelectionOwner` and `pSendEvent` are further relevant
sources for timing and event checks. XTS uses a conventional X transport and
TET configuration. Execution against the helper requires a dedicated
authenticated test-side transport bridge. The included Java suite exercises the
production pipe boundary directly. No XTS result counts towards the helper pass
total.

To reproduce the XTS build, set `DISPLAY` to an isolated Xvfb with core fonts,
then run `meson setup build -Dmanpages=disabled` and
`ninja -C build xts5/tetexec.cfg xts5/Xproto/pChangeProperty xts5/Xproto/pCopyPlane xts5/Xproto/pGetImage`
in that XTS revision. From the XTS source root, run an individual binary
with its generated configuration, for example

```sh
export TET_ROOT="$PWD"
export TET_CONFIG="$PWD/build/xts5/tetexec.cfg"
export TET_CODE="$PWD/xts5/tet_code"
sh xts5/src/bin/scripts/pt build/xts5/Xproto/pChangeProperty
```

[event-2]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:KeyPress
[event-3]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:KeyRelease
[event-4]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:ButtonPress
[event-5]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:ButtonRelease
[event-6]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:MotionNotify
[event-7]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:EnterNotify
[event-8]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:LeaveNotify
[event-9]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:FocusIn
[event-10]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:FocusOut
[event-11]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:KeymapNotify
[event-12]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:Expose
[event-13]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:GraphicsExposure
[event-14]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:NoExposure
[event-15]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:VisibilityNotify
[event-16]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:CreateNotify
[event-17]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:DestroyNotify
[event-18]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:UnmapNotify
[event-19]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:MapNotify
[event-20]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:MapRequest
[event-21]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:ReparentNotify
[event-22]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:ConfigureNotify
[event-23]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:ConfigureRequest
[event-24]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:GravityNotify
[event-25]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:ResizeRequest
[event-26]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:CirculateNotify
[event-27]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:CirculateRequest
[event-28]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:PropertyNotify
[event-29]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:SelectionClear
[event-30]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:SelectionRequest
[event-31]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:SelectionNotify
[event-32]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:ColormapNotify
[event-33]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:ClientMessage
[event-34]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#events:MappingNotify

[error-Request]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Request
[error-Value]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Value
[error-Window]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Window
[error-Pixmap]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Pixmap
[error-Atom]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Atom
[error-Cursor]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Cursor
[error-Font]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Font
[error-Match]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Match
[error-Drawable]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Drawable
[error-Access]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Access
[error-Alloc]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Alloc
[error-Colormap]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Colormap
[error-GContext]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:GContext
[error-IDChoice]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:IDChoice
[error-Name]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Name
[error-Length]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Length
[error-Implementation]: https://xorg.freedesktop.org/releases/current/doc/xproto/x11protocol.html#errors:Implementation
