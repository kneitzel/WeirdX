# Diagnose colors, font aliases and cursors

[Check keyboard configuration and layout](../keyboard/README.md) · [Handbook](../README.md)

## Procedure
<!-- doc: id=graphics.use kind=task audience=user,developer -->
<!-- relates: VISUAL-01 VISUAL-02 VISUAL-03 -->

For an application reporting a missing visual, inspect its requested depth and pixel format. This server presents a single 24-bit TrueColor visual. Use a simple named color and fixed font alias before investigating a complex toolkit theme. X wire byte order and image payload order are separate settings.

For a pointer that changes only on some windows, record the affected window, the cursor resource and whether a pop-up or grab is active. Verify a simple bitmap cursor first.

## Functional specification

| ID | Starting state and action | Observable result |
| --- | --- | --- |
| VISUAL-01 | Look up and allocate red in the fixture colormap. | Lookup reports full red with zero green and blue. Allocation returns pixel 0xff0000. |
| VISUAL-02 | Request a nonexistent font alongside invalid resource operations. | The font request reports a name error while the invalid resource operations retain their individual error codes. |
| VISUAL-03 | Create a bitmap cursor with an invalid hot spot, then a valid one and free its ID. | The first reports a match error. Recoloring the freed ID reports a cursor error. |

## Implementation
<!-- doc: id=graphics.design kind=implementation audience=developer -->
<!-- relates: VISUAL-01 VISUAL-02 VISUAL-03 -->

[TrueColor 55-114](../../helper/src/main/java/de/neitzel/weirdx/helper/TrueColor.java#L55-L114) supplies colormap operations and a read-only color lookup backed by [the bundled names](../../helper/src/main/resources/de/neitzel/weirdx/helper/rgb.txt). [VirtualDesktop 1029-1064](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualDesktop.java#L1029-L1064) handles the font and cursor ID budget. Bitmap cursors use [VirtualCursor](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualCursor.java) while glyph cursor creation uses a fallback. [Raster](../../helper/src/main/java/de/neitzel/weirdx/helper/Raster.java) draws into backing buffers. Display compositing and native stage selection follow afterwards.

## Operations
<!-- doc: id=graphics.ops kind=troubleshooting audience=operator,developer -->
<!-- relates: VISUAL-01 VISUAL-02 VISUAL-03 -->

When a name lookup fails check the exact requested name and available aliases. A valid named color with wrong pixels suggests a later conversion or drawing issue. For cursor errors check the hot spot against the source bitmap dimensions and resource lifetime. See [the opcode inventory](../core.md) for missing font, cursor and colormap cases. A fixed-name match here does not guarantee the same host font rasterization.

## Verification by rule

| Rule | Source | Check and remaining work |
| --- | --- | --- |
| VISUAL-01 | [TrueColor 102-114](../../helper/src/main/java/de/neitzel/weirdx/helper/TrueColor.java#L102-L114) | [CoreWireTest 495-511](../../helper/src/test/java/de/neitzel/weirdx/helper/CoreWireTest.java#L495-L511) · Complete |
| VISUAL-02 | [VirtualDesktop 1029-1040](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualDesktop.java#L1029-L1040) | [CoreWireTest 924-950](../../helper/src/test/java/de/neitzel/weirdx/helper/CoreWireTest.java#L924-L950) · Complete |
| VISUAL-03 | [VirtualDesktop 1042-1064](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualDesktop.java#L1042-L1064) | [CoreWireTest 881-917](../../helper/src/test/java/de/neitzel/weirdx/helper/CoreWireTest.java#L881-L917) · Complete |

[Return to the handbook](../README.md)
