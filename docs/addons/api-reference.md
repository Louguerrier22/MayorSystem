# Addon API Reference

## Service
Load `MayorSystemApi` through Bukkit `ServicesManager`.

```kotlin
val api = server.servicesManager.load(MayorSystemApi::class.java)
```

## MayorSystemApi
```kotlin
fun snapshot(): MayorSystemSnapshot
fun currentMayor(): MayorSnapshot?
fun currentTerm(): TermSnapshot?
fun electionTerm(): TermSnapshot?
fun activePerkIds(): Set<String>
fun allPerkIds(): Set<String>
fun registerPerkSource(owner: Plugin, source: MayorPerkSource): MayorAddonRegistration
```

## Snapshots
Snapshots are immutable DTOs under `mayorSystem.api.snapshot`.

They expose:
- ready state;
- current term;
- election term;
- current mayor;
- active perks;
- display reward state;
- candidates, votes, fake vote adjustments, selected perks, and candidate bio.

Snapshots do not expose mutable config, storage rows, Bukkit players, or internal services.

## Election lifecycle events

Register Bukkit listeners for the concrete event types in `mayorSystem.api.events`. Each event has a zero-based `term` index and fires on the server thread.

| Event | When it fires |
| --- | --- |
| `ElectionOpenedEvent` | The scheduler first observes voting open for the term. |
| `ElectionExtendedEvent` | An election with no eligible candidates moves to a later closing time. |
| `ElectionFinalizedEvent` | The election resolves to `ELECTED` or `VACANT`. The term outcome is visible before perk activation. |

These events are informational. Payloads contain no player identities, ballot details, or live totals. MayorSystem emits them independently of its announcement settings. Listeners receive transitions during runtime, including finalization of an overdue unresolved term. An elected result follows a committed winner write. Events are delivered in process without a replay queue. Keep listeners short and use the existing perk events when you need to observe perk application or cleanup.

## Threading
Call API methods from the server thread unless MayorSystem documents a method as async-safe. Addons should do their own expensive work asynchronously and return to the server thread before touching Bukkit state.

## Internal Classes
Do not import from:
- `mayorSystem.platform`
- `mayorSystem.service`
- `mayorSystem.data`
- `mayorSystem.config`
- `mayorSystem.ui`
- `mayorSystem.system`
- `mayorSystem.elections`
- `mayorSystem.perks`

Only `mayorSystem.api`, `mayorSystem.api.snapshot`, and `mayorSystem.api.events` are supported for addons.
