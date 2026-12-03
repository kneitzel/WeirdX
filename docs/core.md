# Initial X11 core coverage

Names follow X.Org Xproto.h (Debian bookworm x11proto-dev). The original Client dispatcher is reference material. Unqualified rows require implementation review and conformance tests. Probe support means only the Xlib setup/roundtrip fixture exercises the stated subset. No general conformance claim.

| Opcode | Request | Fork status |
|---:|---|---|
| 1 | CreateWindow | Unqualified |
| 2 | ChangeWindowAttributes | Unqualified |
| 3 | GetWindowAttributes | Unqualified |
| 4 | DestroyWindow | Unqualified |
| 5 | DestroySubwindows | Unqualified |
| 6 | ChangeSaveSet | Unqualified |
| 7 | ReparentWindow | Unqualified |
| 8 | MapWindow | Unqualified |
| 9 | MapSubwindows | Unqualified |
| 10 | UnmapWindow | Unqualified |
| 11 | UnmapSubwindows | Unqualified |
| 12 | ConfigureWindow | Unqualified |
| 13 | CirculateWindow | Unqualified |
| 14 | GetGeometry | Unqualified |
| 15 | QueryTree | Unqualified |
| 16 | InternAtom | Unqualified |
| 17 | GetAtomName | Unqualified |
| 18 | ChangeProperty | Unqualified |
| 19 | DeleteProperty | Unqualified |
| 20 | GetProperty | Fixture reports absent properties |
| 21 | ListProperties | Unqualified |
| 22 | SetSelectionOwner | Unqualified |
| 23 | GetSelectionOwner | Unqualified |
| 24 | ConvertSelection | Unqualified |
| 25 | SendEvent | Unqualified |
| 26 | GrabPointer | Unqualified |
| 27 | UngrabPointer | Unqualified |
| 28 | GrabButton | Unqualified |
| 29 | UngrabButton | Unqualified |
| 30 | ChangeActivePointerGrab | Unqualified |
| 31 | GrabKeyboard | Unqualified |
| 32 | UngrabKeyboard | Unqualified |
| 33 | GrabKey | Unqualified |
| 34 | UngrabKey | Unqualified |
| 35 | AllowEvents | Unqualified |
| 36 | GrabServer | Unqualified |
| 37 | UngrabServer | Unqualified |
| 38 | QueryPointer | Unqualified |
| 39 | GetMotionEvents | Unqualified |
| 40 | TranslateCoords | Unqualified |
| 41 | WarpPointer | Unqualified |
| 42 | SetInputFocus | Unqualified |
| 43 | GetInputFocus | Fixture returns root focus, Xlib roundtrip |
| 44 | QueryKeymap | Unqualified |
| 45 | OpenFont | Unqualified |
| 46 | CloseFont | Unqualified |
| 47 | QueryFont | Unqualified |
| 48 | QueryTextExtents | Unqualified |
| 49 | ListFonts | Unqualified |
| 50 | ListFontsWithInfo | Unqualified |
| 51 | SetFontPath | Unqualified |
| 52 | GetFontPath | Unqualified |
| 53 | CreatePixmap | Unqualified |
| 54 | FreePixmap | Unqualified |
| 55 | CreateGC | Fixture consumes default GC creation |
| 56 | ChangeGC | Unqualified |
| 57 | CopyGC | Unqualified |
| 58 | SetDashes | Unqualified |
| 59 | SetClipRectangles | Unqualified |
| 60 | FreeGC | Fixture consumes GC release |
| 61 | ClearArea | Unqualified |
| 62 | CopyArea | Unqualified |
| 63 | CopyPlane | Unqualified |
| 64 | PolyPoint | Unqualified |
| 65 | PolyLine | Unqualified |
| 66 | PolySegment | Unqualified |
| 67 | PolyRectangle | Unqualified |
| 68 | PolyArc | Unqualified |
| 69 | FillPoly | Unqualified |
| 70 | PolyFillRectangle | Unqualified |
| 71 | PolyFillArc | Unqualified |
| 72 | PutImage | Unqualified |
| 73 | GetImage | Unqualified |
| 74 | PolyText8 | Unqualified |
| 75 | PolyText16 | Unqualified |
| 76 | ImageText8 | Unqualified |
| 77 | ImageText16 | Unqualified |
| 78 | CreateColormap | Unqualified |
| 79 | FreeColormap | Unqualified |
| 80 | CopyColormapAndFree | Unqualified |
| 81 | InstallColormap | Unqualified |
| 82 | UninstallColormap | Unqualified |
| 83 | ListInstalledColormaps | Unqualified |
| 84 | AllocColor | Unqualified |
| 85 | AllocNamedColor | Unqualified |
| 86 | AllocColorCells | Unqualified |
| 87 | AllocColorPlanes | Unqualified |
| 88 | FreeColors | Unqualified |
| 89 | StoreColors | Unqualified |
| 90 | StoreNamedColor | Unqualified |
| 91 | QueryColors | Unqualified |
| 92 | LookupColor | Unqualified |
| 93 | CreateCursor | Unqualified |
| 94 | CreateGlyphCursor | Unqualified |
| 95 | FreeCursor | Unqualified |
| 96 | RecolorCursor | Unqualified |
| 97 | QueryBestSize | Unqualified |
| 98 | QueryExtension | Fixture advertises no extensions |
| 99 | ListExtensions | Unqualified |
| 100 | ChangeKeyboardMapping | Unqualified |
| 101 | GetKeyboardMapping | Unqualified |
| 102 | ChangeKeyboardControl | Unqualified |
| 103 | GetKeyboardControl | Unqualified |
| 104 | Bell | Unqualified |
| 105 | ChangePointerControl | Unqualified |
| 106 | GetPointerControl | Unqualified |
| 107 | SetScreenSaver | Unqualified |
| 108 | GetScreenSaver | Unqualified |
| 109 | ChangeHosts | Unqualified |
| 110 | ListHosts | Unqualified |
| 111 | SetAccessControl | Unqualified |
| 112 | SetCloseDownMode | Unqualified |
| 113 | KillClient | Unqualified |
| 114 | RotateProperties | Unqualified |
| 115 | ForceScreenSaver | Unqualified |
| 116 | SetPointerMapping | Unqualified |
| 117 | GetPointerMapping | Unqualified |
| 118 | SetModifierMapping | Unqualified |
| 119 | GetModifierMapping | Unqualified |
| 127 | NoOperation | Fixture consumes no-op |

120–126 are reserved. Setup is qualified separately in SetupTest. Events, errors, visuals, response sequencing and extension conformance belong to the subsequent core inventory.
