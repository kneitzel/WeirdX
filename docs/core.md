# X11 core pilot coverage

Names follow X.Org Xproto.h (Debian bookworm x11proto-dev). The original Client dispatcher is reference material. Pilot entries describe the exercised application subset. Full opcode semantics, including grabs, colormaps, raster functions, font matching, input propagation and stacking, remain subject to the core conformance ticket. Probe support means only the Xlib setup/roundtrip fixture exercises the stated subset. No general conformance claim.

| Opcode | Request | Fork status |
|---:|---|---|
| 1 | CreateWindow | Pilot · Window with parent, placement, colors and mask |
| 2 | ChangeWindowAttributes | Pilot · Background, border and per-client masks |
| 3 | GetWindowAttributes | Pilot · Pilot attributes and map state |
| 4 | DestroyWindow | Pilot · Release window and descendants |
| 5 | DestroySubwindows | Unqualified |
| 6 | ChangeSaveSet | Unqualified |
| 7 | ReparentWindow | Unqualified |
| 8 | MapWindow | Pilot · Map and expose |
| 9 | MapSubwindows | Pilot · Map children |
| 10 | UnmapWindow | Pilot · Unmap |
| 11 | UnmapSubwindows | Pilot · Unmap children |
| 12 | ConfigureWindow | Pilot · Move and resize |
| 13 | CirculateWindow | Unqualified |
| 14 | GetGeometry | Pilot · Window and pixmap geometry |
| 15 | QueryTree | Pilot · Parent and children |
| 16 | InternAtom | Pilot · Bounded atom table |
| 17 | GetAtomName | Pilot · Atom names |
| 18 | ChangeProperty | Pilot · Window properties, format 8/16/32, replace |
| 19 | DeleteProperty | Pilot · Delete window property |
| 20 | GetProperty | Pilot · Bounded window property slices |
| 21 | ListProperties | Unqualified |
| 22 | SetSelectionOwner | Pilot root/None, predefined selections, CurrentTime |
| 23 | GetSelectionOwner | Pilot selection lookup and owner disconnect |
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
| 38 | QueryPointer | Pilot · Virtual pointer and modifier state |
| 39 | GetMotionEvents | Unqualified |
| 40 | TranslateCoords | Pilot · Relative coordinates and child |
| 41 | WarpPointer | Pilot · Virtual motion only |
| 42 | SetInputFocus | Pilot · Window, None or PointerRoot, CurrentTime |
| 43 | GetInputFocus | Pilot independent focus and revert per display |
| 44 | QueryKeymap | Unqualified |
| 45 | OpenFont | Pilot · Fixed font alias |
| 46 | CloseFont | Pilot · Release font |
| 47 | QueryFont | Pilot · Fixed metrics |
| 48 | QueryTextExtents | Pilot · Fixed extents |
| 49 | ListFonts | Pilot · Fixed font listing |
| 50 | ListFontsWithInfo | Pilot · Fixed font information |
| 51 | SetFontPath | Unqualified |
| 52 | GetFontPath | Unqualified |
| 53 | CreatePixmap | Pilot · Depth 1 and 24 pixmaps |
| 54 | FreePixmap | Pilot removal and budget reclamation |
| 55 | CreateGC | Pilot · Bounded software GC |
| 56 | ChangeGC | Pilot · Pilot GC attributes |
| 57 | CopyGC | Unqualified |
| 58 | SetDashes | Unqualified |
| 59 | SetClipRectangles | Pilot · Rectangle clips and origin |
| 60 | FreeGC | Pilot GC removal |
| 61 | ClearArea | Pilot · Fill background and expose |
| 62 | CopyArea | Pilot · Clipped drawable copy |
| 63 | CopyPlane | Unqualified |
| 64 | PolyPoint | Pilot · Points |
| 65 | PolyLine | Pilot · Lines |
| 66 | PolySegment | Pilot · Segments |
| 67 | PolyRectangle | Pilot · Rectangle outlines |
| 68 | PolyArc | Pilot · Arc outlines |
| 69 | FillPoly | Pilot · Filled polygon |
| 70 | PolyFillRectangle | Pilot · Filled rectangles |
| 71 | PolyFillArc | Pilot · Filled arcs |
| 72 | PutImage | Pilot · Bounded bitmap and ZPixmap input |
| 73 | GetImage | Pilot · Bounded ZPixmap readback |
| 74 | PolyText8 | Pilot · Fixed 8-bit text |
| 75 | PolyText16 | Pilot · Fixed 16-bit text |
| 76 | ImageText8 | Pilot · Fixed opaque 8-bit text |
| 77 | ImageText16 | Pilot · Fixed opaque 16-bit text |
| 78 | CreateColormap | Unqualified |
| 79 | FreeColormap | Unqualified |
| 80 | CopyColormapAndFree | Unqualified |
| 81 | InstallColormap | Unqualified |
| 82 | UninstallColormap | Unqualified |
| 83 | ListInstalledColormaps | Unqualified |
| 84 | AllocColor | Pilot · TrueColor pixel |
| 85 | AllocNamedColor | Unqualified |
| 86 | AllocColorCells | Unqualified |
| 87 | AllocColorPlanes | Unqualified |
| 88 | FreeColors | Unqualified |
| 89 | StoreColors | Unqualified |
| 90 | StoreNamedColor | Unqualified |
| 91 | QueryColors | Pilot · TrueColor lookup |
| 92 | LookupColor | Unqualified |
| 93 | CreateCursor | Unqualified |
| 94 | CreateGlyphCursor | Pilot · Virtual cursor ID |
| 95 | FreeCursor | Pilot · Release cursor ID |
| 96 | RecolorCursor | Pilot · Validate virtual cursor ID |
| 97 | QueryBestSize | Unqualified |
| 98 | QueryExtension | Fixture advertises no extensions |
| 99 | ListExtensions | Unqualified |
| 100 | ChangeKeyboardMapping | Unqualified |
| 101 | GetKeyboardMapping | Pilot · US core keymap |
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
| 119 | GetModifierMapping | Pilot · Core modifier mapping |
| 127 | NoOperation | Fixture consumes no-op |

120–126 are reserved. Setup is qualified separately in SetupTest. Events, errors, visuals, response sequencing and extension conformance belong to the subsequent core inventory.
