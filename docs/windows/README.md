# Choose a shared screen or rootless presentation

[Manage shared resources and event ordering](../resources/README.md) · [Handbook](../README.md) · [Check keyboard configuration and layout](../keyboard/README.md)

## Procedure
<!-- doc: id=windows.use kind=task audience=user,developer -->
<!-- relates: WINDOW-01 WINDOW-02 -->

Start in normal visible mode for one virtual screen. Choose `--rootless` before launch when separate native top-level windows are preferable. Compare a main window, transient dialog, menu and tooltip in both modes. Headless execution verifies protocol and pixel state without native window interaction.

## Functional specification

| ID | Starting state and action | Observable result |
| --- | --- | --- |
| WINDOW-01 | Copy a clipped pixmap to a window, map it, then destroy it. | The mapped frame has the expected damaged rectangle and clipped pixels. The retired window no longer has valid geometry. |
| WINDOW-02 | Close a rootless window supporting WM_DELETE_WINDOW. | The server requests deletion through the window protocol. |

## Implementation
<!-- doc: id=windows.design kind=implementation audience=developer -->
<!-- relates: WINDOW-01 WINDOW-02 -->

[VirtualDesktop 1984-2054](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualDesktop.java#L1984-L2054) assembles rootless surfaces and handles close requests. [RootlessScreen 44-120](../../helper/src/main/java/de/neitzel/weirdx/helper/RootlessScreen.java#L44-L120) maps those surfaces and popups to stages. In the shared path [VirtualDesktop 2069-2106](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualDesktop.java#L2069-L2106) composites damaged pixels and [FxScreen 178-205](../../helper/src/main/java/de/neitzel/weirdx/helper/FxScreen.java#L178-L205) hands updates to JavaFX. The [presentation contract](../../README.md#display-and-input) covers scale, ownership and close behavior.

## Operations
<!-- doc: id=windows.ops kind=troubleshooting audience=operator,developer -->
<!-- relates: WINDOW-01 WINDOW-02 -->

If no native stage opens, check visibility, successful setup and whether a window has actually been mapped. For popup placement problems capture relative positions and display scale. Use the headless pixel test to separate clipping problems from native stage placement. The external [test client](https://github.com/kneitzel/SSHAutoConnect/blob/9513005f10892c87d80231e5c18be0123d4d073c/prototypes/private-x11/fixture/rootless-client.c#L27-L32) registers for window deletion and [checks the message](https://github.com/kneitzel/SSHAutoConnect/blob/9513005f10892c87d80231e5c18be0123d4d073c/prototypes/private-x11/fixture/rootless-client.c#L68-L76). Repeat the SSH/UI qualification on a graphical Linux desktop for GTK and Qt.

## Verification by rule

| Rule | Source | Check and remaining work |
| --- | --- | --- |
| WINDOW-01 | [VirtualDesktop 2069-2106](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualDesktop.java#L2069-L2106) | [DesktopPixelsTest 17-89](../../helper/src/test/java/de/neitzel/weirdx/helper/DesktopPixelsTest.java#L17-L89) · Complete |
| WINDOW-02 | [VirtualDesktop 1941-1946](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualDesktop.java#L1941-L1946) | [Cross-project test](https://github.com/kneitzel/SSHAutoConnect/blob/9513005f10892c87d80231e5c18be0123d4d073c/prototypes/private-x11/src/test/java/de/kneitzel/runtime/IsolationTest.java#L307-L349) · Complete |

[Return to the handbook](../README.md)
