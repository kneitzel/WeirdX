# Integrate the framed helper

[Trace a socket session](../streams/README.md) · [Handbook](../README.md) · [Select trust and retire authorizations](../trust/README.md)

## Procedure
<!-- doc: id=pipes.use kind=task audience=user,developer -->
<!-- relates: PIPE-01 PIPE-02 PIPE-03 -->

Use this path only with a parent implementing the [private wire format](../../README.md#private-display-process). Write the version and a fresh 16-byte local cookie, then wait for the echoed version. Open a slot with a translated setup before sending whole requests. Poll events, close the slot, then close the input stream when retiring the display. Keep diagnostics off the binary stdout channel.

## Functional specification

| ID | Starting state and action | Observable result |
| --- | --- | --- |
| PIPE-01 | Translate complete and truncated setups in the two supported wire orders. | Valid setup replaces the cookie and normalizes padding. Truncated setup fails. |
| PIPE-02 | Close one slot and try to reopen it with the wrong authorization. | The failed slot is rejected and an existing peer can still receive a reply. |
| PIPE-03 | Supply a truncated header or frame larger than the maximum. | The dispatcher fails the stream with an input error. |

## Implementation
<!-- doc: id=pipes.design kind=implementation audience=developer -->
<!-- relates: PIPE-01 PIPE-02 PIPE-03 -->

[DisplayProtocol 6-30](../../core/src/main/java/de/neitzel/weirdx/core/DisplayProtocol.java#L6-L30) defines two versions, slot and frame limits, four operations and the rejection sentinel. IPC fields use big-endian order independently of the embedded client order. [Setup 31-93](../../core/src/main/java/de/neitzel/weirdx/core/Setup.java#L31-L93) validates and translates the setup. [DisplayHelper 29-65](../../helper/src/main/java/de/neitzel/weirdx/helper/DisplayHelper.java#L29-L65) checks version, slot, length and payload. The pipe OPEN path passes the unrestricted startup policy to the session. Use the standalone command when the launch contract requires the restricted startup flag.

## Operations
<!-- doc: id=pipes.ops kind=troubleshooting audience=operator,developer -->
<!-- relates: PIPE-01 PIPE-02 PIPE-03 -->

A rejection belongs to a framed operation. An invalid version or frame length can end the dispatcher. Do not resume a broken stream mid-frame. Retire that process, release the parent channels and restart with fresh session state. Check for an accidental standalone launcher when no version echo arrives.

## Verification by rule

| Rule | Source | Check and remaining work |
| --- | --- | --- |
| PIPE-01 | [Setup 31-93](../../core/src/main/java/de/neitzel/weirdx/core/Setup.java#L31-L93) | [SetupTest 15-36](../../core/src/test/java/de/neitzel/weirdx/core/SetupTest.java#L15-L36) · Complete |
| PIPE-02 | [DisplayHelper 47-65](../../helper/src/main/java/de/neitzel/weirdx/helper/DisplayHelper.java#L47-L65) | [DisplayHelperTest 13-38](../../helper/src/test/java/de/neitzel/weirdx/helper/DisplayHelperTest.java#L13-L38) · Complete |
| PIPE-03 | [DisplayHelper 29-46](../../helper/src/main/java/de/neitzel/weirdx/helper/DisplayHelper.java#L29-L46) | [DisplayHelperTest 41-47](../../helper/src/test/java/de/neitzel/weirdx/helper/DisplayHelperTest.java#L41-L47) · Complete |

[Return to the handbook](../README.md)
