# Trace a socket session

[Launch and stop a private display](../server/README.md) · [Handbook](../README.md) · [Integrate the framed helper](../pipes/README.md)

## Procedure
<!-- doc: id=streams.use kind=task audience=user,developer -->
<!-- relates: STREAM-01 STREAM-02 STREAM-03 -->

Open two local clients against one disposable display. Observe the shared root and distinct resource bases in their setup replies. Send a focus query on one connection while the other has no work. Keep each client stream ordered. A property change on a second client may create a notification on the first without a new request from the first.

## Functional specification

| ID | Starting state and action | Observable result |
| --- | --- | --- |
| STREAM-01 | Start a partial request and leave a second client active. | The incomplete stream closes after a delay and the peer still answers. |
| STREAM-02 | Interleave focus requests with property changes from another socket. | Events and replies stay framed and sequence numbers do not regress in the tested interval. |
| STREAM-03 | Disconnect a client and connect again. | The released resource base becomes reusable and a new focus query succeeds. |

## Implementation
<!-- doc: id=streams.design kind=implementation audience=developer -->
<!-- relates: STREAM-01 STREAM-02 STREAM-03 -->

[Setup 43-68](../../core/src/main/java/de/neitzel/weirdx/core/Setup.java#L43-L68) reads a 48-byte setup with a 12-byte header, padded protocol name and 16 bytes of authorization. The wire marker chooses big- or little-endian order for the client. A successful setup does not imply support for all extensions that a toolkit may query next.

The slot allocator in [LocalDisplayServer 129-159](../../helper/src/main/java/de/neitzel/weirdx/helper/LocalDisplayServer.java#L129-L159) reserves one of eight slots. A semaphore separately limits simultaneous setup reads to two. The server reads a complete request using the client's order, serializes replies and event delivery for that connection and cancels outstanding event work during closure. [DisplaySession 45-107](../../helper/src/main/java/de/neitzel/weirdx/helper/DisplaySession.java#L45-L107) guards the display, checks authorization lifetime and assigns sequences. The shared [limits](../../README.md#private-display-process) distinguish these counters from graphics budgets.

## Operations
<!-- doc: id=streams.ops kind=troubleshooting audience=operator,developer -->
<!-- relates: STREAM-01 STREAM-02 STREAM-03 -->

Distinguish an idle healthy client from one that has started a request and then stalled. The latter is subject to the five-second deadline. Check both ends of the stream and any adapter when a client disconnects. A peer should continue responding. Reconnect with fresh setup and discard stale resource identifiers.

## Verification by rule

| Rule | Source | Check and remaining work |
| --- | --- | --- |
| STREAM-01 | [LocalDisplayServer 239-255](../../helper/src/main/java/de/neitzel/weirdx/helper/LocalDisplayServer.java#L239-L255) | [StandaloneSocketTest 90-103](../../sshautoconnect-weirdx/src/test/java/de/neitzel/weirdx/server/StandaloneSocketTest.java#L90-L103) · Complete |
| STREAM-02 | [LocalDisplayServer 191-209](../../helper/src/main/java/de/neitzel/weirdx/helper/LocalDisplayServer.java#L191-L209) | [StandaloneSocketTest 120-155](../../sshautoconnect-weirdx/src/test/java/de/neitzel/weirdx/server/StandaloneSocketTest.java#L120-L155) · Complete |
| STREAM-03 | [LocalDisplayServer 202-209](../../helper/src/main/java/de/neitzel/weirdx/helper/LocalDisplayServer.java#L202-L209) | [StandaloneSocketTest 67-85](../../sshautoconnect-weirdx/src/test/java/de/neitzel/weirdx/server/StandaloneSocketTest.java#L67-L85) · Complete |

[Return to the handbook](../README.md)
