# Bot workflows (Minecraft 26.3)

## Combat Brain presets

In a private singleplayer world, stop Combat Brain and run `.combat-brain preset sword`, `.combat-brain preset crystal`, or `.combat-brain preset mace`. The preset writes settings but does not start the module, restrict weapons, supply gear, or replace the combat engine. Run `.combat-brain` to toggle it. Crystal enables existing explosive offense, including anchors and beds where eligible. Other settings remain configurable.

## Capture and build

Set corners with `#sel pos1 <x> <y> <z>` and `#sel pos2 <x> <y> <z>` in a private singleplayer world. Run `.build-capture <name>` to export the latest selection, then `#build <name>.schem <x> <y> <z>` to replay it. Capture accepts loaded selections up to 32 blocks per axis and 4,096 blocks total. It saves block states, not block entities, contents, or placement order. It never overwrites a file. Replay into empty terrain: Baritone can remove mismatched blocks, including blocks where the capture expects air.

## Other automation

- Area clearing: `#sel cleararea` or Meteor Excavator. Do not run both with another build active.
- Ore mining: `#mine <block>` or Infinity Miner. Check what landed in inventory, not just blocks broken.
- Trees: `#get plan oak_log 8`, then `#get oak_log 8` if the plan selects a tree source. `#get status` reports progress; `#get cancel` stops.
- Trading: `#get trades <item>` and `#get plan <item> <count>` use known offers. Use Auto Trader for a merchant screen you open yourself.
- Elytra Pilot: `#elytra supported`, `#goal <x> <y> <z>`, then `#elytra`. Read Baritone's first-use prompt and leave Meteor Elytra Fly off while Baritone is steering.
- Pearl Catch: enable `alert-nearby` in Pearl Predict. It warns once per loaded pearl from another non-friend player if a block impact is predicted within 3.5 blocks and 20 ticks. Trapping and interception are separate settings.
