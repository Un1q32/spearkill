# Spear Lunge

A Meteor Client addon for Minecraft **26.3 and 26.4.1**, based on Trouser-Streak's `SpearKill`.

The base Lunge/Blink module plus:

- **Optional target prediction.** `Target Prediction` controls how far ahead to aim; set it to `0` to aim directly at the target. It uses an intercept-time lead based on the target's observed velocity and closing speed.
- **Physics prediction engine.** With `Prediction Engine` set to `Physics` (the default), the target is simulated tick by tick using a port of the vanilla 26.3 player movement code: ground and air friction (block slipperiness and friction/air-drag attributes), sprint speed and sprint-jump boost, jump delay and bunny-hops, gravity (including slow falling and levitation), soul sand/honey speed factors, elytra flight with firework boosts and turn rate, water and lava movement, cobweb/berry bush/powder snow slowdowns, slime and bed bounces, step-up, sneak edge back-off, and full block collisions. The target's movement input is worked out by inverting the vanilla movement step from its observed motion. The aim point is the first simulated position you can reach in time. The simulation is pushed ahead by your ping (`Ping Compensation`), because what you see is half a ping old and your lunge lands half a ping later. For elytra targets it starts from the exact velocity the server sends, keeps their measured turn and pitch rates going, and counts each firework attached to them, using the rocket's flight duration to work out how long the boost lasts. `Linear` keeps the old velocity extrapolation.
- **Pathfinding.** If the straight flight to the target (or to the FromAbove point) is blocked, the lunge plans a 3D A* flight path through open air around the obstacles, avoiding lava, fire, magma, cobwebs, cactus and similar blocks, and follows it. It flies straight again as soon as the target is in clear line. `FromAbove` no longer insists on the dive: if the point above the target or the drop from it is blocked, it goes for the target directly and paths around obstacles. `Auto_FromAboveFirst` behaves the same, plus the optional radius check from `Trigger Distance Validition`.
- **Automatic elytra handling.** Fall-flying players are chased directly (`DirectionBased`). With the `Linear` engine the lateral lead is also capped at 1 block; the `Physics` engine models elytra flight, so its lead is not capped. Other targets keep your configured `Lunge Direction` and normal prediction. Turn off `Elytra Handling` to use the old behavior for every target.
- **FromAbove fall protection.** While using `FromAbove`, the module caps the descent and resets fall distance on the way down, so the dive itself cannot deal fall damage. It does not import, toggle, or modify Meteor NoFall. Turn off `FromAbove Fall Protection` for full-speed dives with normal fall damage.
- **Re-engage.** If a pass reaches the target and it is still alive, or if you start too close to the target, the module backs off to `Retreat Distance`, waits `Re-engage Delay`, and lunges again. It backs off in whichever direction has the most room; in small rooms it goes as far as it can and lunges from there, and it gives up on a retreat after 40 ticks at most.
- **Low ceilings.** Spears can't hit anything closer than 2 blocks, so the lunge stops in stabbing range instead of landing on or past the target. That matters most on short, flat runs under 2-block ceilings. Aim is refreshed after each move (with `Silent Aim`), and it hovers slightly over carpet edges.
- **Clean hits.** With `Silent Aim` on, the spear only points at the target when the hit will count. The server starts the 10-tick hit cooldown on any contact, even one too slow to do damage.
- **Auto recharge.** A held spear stops doing damage after a while (about 9 seconds for netherite), so it is lowered and raised again when that runs out.
- **Unstick.** Steps are shortened at doorways and ledges so the lunge doesn't catch on corners. If it still stops moving for a few ticks, it re-plans cell by cell and skips the FromAbove climb, then backs off for a new pass (with `Re-engage` on).
- **Crosshair targeting.** It picks the visible, on-screen target closest to your crosshair (nothing behind walls; armor stands only if whitelisted). With `Silent Aim` on it follows your crosshair while the spear charges. After a kill it picks again.
- **Lock on.** With `Lock On` on (the default), it stays on one target from launch until it dies, leaves `Max Targeting Range`, or you let go of right click, no matter where you look. Turn it off to pick whoever is closest to your crosshair on every pass.
- **Silent aim.** With `Silent Aim` on (the default), the aim is only in the packets sent to the server, so your camera stays free. Turn it off to lock the camera on the target.
- **NoFall is never touched.** There is no NoFall setting, import, or toggle. Use Meteor NoFall normally.

## Usage

1. Put the jar in your `mods` folder next to Meteor Client.
2. Enable **Spear Lunge** in **Combat**.
3. Hold a spear, put your crosshair near the target, and hold right click.

`Re-engage` is on by default. Turning it off restores the original `Stop on target` behavior. Setting `Target Prediction` to `0` aims directly at the target.

## Main settings

| Setting | Default | Description |
| --- | --- | --- |
| `Mode` | Lunge | Lunge uses velocity; Blink delays movement packets. |
| `Max Targeting Range` | 256 | Maximum acquisition range. |
| `Target List Mode` | Blacklist | Whitelist or blacklist the selected entity types. |
| `Target Entities` | empty | Entity types to include/exclude. |
| `Ignore Friends` | off | Never target Meteor friends. |
| `Silent Aim` | on | Aim server-side only; your camera is not moved. |
| `Lock On` | on | Stay on one target instead of re-picking every pass. |
| `Lunge Direction` | FromAbove | DirectionBased, FromAbove, or Auto_FromAboveFirst. |
| `Above Height` | 10.0 | Height above the target used by FromAbove. |
| `Above Height Trigger Distance` | 3.0 | Distance to the above point before diving at the target. |
| `FromAbove Fall Protection` | on | Caps the FromAbove descent and resets fall distance. Off = full-speed dives with normal fall damage. |
| `SpearVelocity` | 5.0 | Velocity applied toward the target. |
| `Pathfinding` | on | Path around obstacles instead of flying into them; FromAbove falls back to it when the above approach is blocked. |
| `Pathfinding Max Nodes` | 4000 | Search budget per path. |
| `Render Flight Path` | off | Draw the path being followed. |
| `Stop on target` | on | Original SpearKill stop-at-target behavior (when Re-engage is off). |
| `Stop Distance` | 2.0 | Hitbox distance used by the original stop and by the close-range re-engage trigger. |
| `Re-engage` | on | Back off and lunge again if the target survives a pass or you start too close. |
| `Retreat Distance` | 8.0 | Minimum distance to back away to before re-engaging. Direct lunges back off further if `SpearVelocity` needs a longer run-up (about 13 blocks at 10). Less if there isn't room. |
| `Retreat Speed` | 10.0 | Speed used while backing away (at most 7 is used, so the server does not rubber-band you). |
| `Re-engage Delay` | 0 | Ticks to wait after backing off before lunging again. |
| `Target Prediction` | 1.0 | Intercept lead: 0 = no lead, 1 = estimated intercept, 2 = double. |
| `Lead Falloff` | 4.0 | Lead fades to zero within this distance, so the last stretch is a direct chase. |
| `Hitbox Aim Range` | 4.0 | Within this distance, look at the real hitbox (for the stab) while still flying to the lead point. |
| `Prediction Engine` | Physics | Physics = vanilla movement simulation; Linear = velocity extrapolation. |
| `Prediction Ticks` | 30 | How far ahead the physics engine simulates. |
| `Ping Compensation` | 100% | Extra look-ahead as a % of your round-trip ping. |
| `Render Prediction` | off | Draw the simulated path and intercept box. |
| `Elytra Handling` | on | Fall-flying players use `DirectionBased` (plus a 1-block lateral lead cap with `Linear`); other targets keep `Lunge Direction` and normal prediction. |
| `Lunge Delay Modifier` | 100% | How long to wait for the spear charge. |

When `Elytra Handling` is on, a fall-flying player is always chased with `DirectionBased`; your `Lunge Direction` and `Target Prediction` still apply normally to every other target.

Blink settings are preserved from the original module.

## Build

```bash
./gradlew build --refresh-dependencies
```

The jar is `build/libs/spear-lunge-1.0.0.jar`.

## NoFall

The module does not import, toggle, or otherwise modify Meteor NoFall. Enable NoFall normally and the lunge will leave it alone.

`FromAbove` uses its own descent cap and packet-based fall-distance reset. That code is local to this module; it does not read or change NoFall's settings.

## Credits

Original SpearKill: **etianl**  
Blink mode: **Kimtaeho**  
Original project: [Trouser-Streak](https://github.com/etianl/Trouser-Streak)

## Warning

This is a blatant combat/movement addon. Only use it where cheating is allowed.
