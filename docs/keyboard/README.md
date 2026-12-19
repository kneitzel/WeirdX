# Check keyboard configuration and layout

[Choose a shared screen or rootless presentation](../windows/README.md) · [Handbook](../README.md) · [Diagnose colors, font aliases and cursors](../graphics/README.md)

## Procedure
<!-- doc: id=keyboard.use kind=task audience=user,developer -->
<!-- relates: KEYS-01 KEYS-02 KEYS-03 -->

For the default virtual US layout omit the optional file. To set a layout or rules, write the [version-one format](../../README.md#standalone-x11-server) in the private directory and pass `--keyboard-config-v1 FILE`. Select the local source and virtual target independently. Check a character requiring a modifier group such as @ on a German layout.

## Functional specification

| ID | Starting state and action | Observable result |
| --- | --- | --- |
| KEYS-01 | Read a valid file containing one Option+L text rule. | The configuration exposes the requested rule and creates the readiness marker. |
| KEYS-02 | Enter Option+L into the German map in both presentations. | The key sequence uses the published Mode_switch group for @. |
| KEYS-03 | Change one display's mapping and enter identical text on another display. | The first uses its remapped code and the other keeps its original sequence. |

## Implementation
<!-- doc: id=keyboard.design kind=implementation audience=developer -->
<!-- relates: KEYS-01 KEYS-02 KEYS-03 -->

[KeyboardConfiguration 64-99](../../helper/src/main/java/de/neitzel/weirdx/helper/KeyboardConfiguration.java#L64-L99) reads a bounded file, rejects duplicate triggers and trailing data and creates the adjacent `.ready` file. [LocalDisplayServer 95-103](../../helper/src/main/java/de/neitzel/weirdx/helper/LocalDisplayServer.java#L95-L103) reads it before binding. Thus the marker confirms parsing only. [FxKeyboard](../../helper/src/main/java/de/neitzel/weirdx/helper/FxKeyboard.java) handles JavaFX events, while [VirtualInput](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualInput.java) holds the per-display mapping.

## Operations
<!-- doc: id=keyboard.ops kind=troubleshooting audience=operator,developer -->
<!-- relates: KEYS-01 KEYS-02 KEYS-03 -->

Wait for the socket and a successful setup even when the marker exists. On failure check for an older server, stale session directory, unsupported key name or duplicate trigger. Restart with fresh files. If only one client is affected, compare its remapping requests with the original virtual map before changing host settings.

## Verification by rule

| Rule | Source | Check and remaining work |
| --- | --- | --- |
| KEYS-01 | [KeyboardConfiguration 64-87](../../helper/src/main/java/de/neitzel/weirdx/helper/KeyboardConfiguration.java#L64-L87) | [KeyboardInputTest 189-203](../../helper/src/test/java/de/neitzel/weirdx/helper/KeyboardInputTest.java#L189-L203) · Complete |
| KEYS-02 | [FxKeyboard](../../helper/src/main/java/de/neitzel/weirdx/helper/FxKeyboard.java) | [KeyboardInputTest 45-55](../../helper/src/test/java/de/neitzel/weirdx/helper/KeyboardInputTest.java#L45-L55) · Complete |
| KEYS-03 | [VirtualInput](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualInput.java) | [KeyboardInputTest 62-70](../../helper/src/test/java/de/neitzel/weirdx/helper/KeyboardInputTest.java#L62-L70) · Complete |

[Return to the handbook](../README.md)
