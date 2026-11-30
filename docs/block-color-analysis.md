# Block material analysis

Implemented 2026-10-04 for Minecraft 1.21.10. This document covers the mod's
read-only palette computations and agent/MCP contract.

## Shared service and bundled catalog

`palette/PaletteColorSpace.java`, `MaterialStatistics.java` and `MaterialPalette.java`
are common/server-safe Java code. They do not depend on client rendering, JavaScript,
a browser, a filesystem checkout or a running world. The JAR embeds
`data/mineagent/block_material_analysis.json`: 1,163 catalog types with English and
Chinese names, historical Java numeric aliases, native bounds, material families,
face colours, alpha coverage, reference biome tint, render layer, surface mixtures
and eight sets of per-channel variances. The 1,159 visible types participate in
analysis; grouping normally yields 806 visible material representatives.

Geometry classes are computed from resolved native model elements:

1. `cube`: a complete six-face 1×1×1 cube, including oriented logs.
2. `planes`: all elements have a zero-thickness dimension, including crossed plants.
   This takes precedence over size, so a complete two-block rose remains `planes`.
3. `special`: block-entity renderer models or native bounds extending beyond a unit
   block. Beds and banners retain their full native dimensions in `bounds`.
4. `other`: remaining geometry.

Families use exact resolved texture/tint identity, with an explicit cake decoration
family. Wool and coloured terracotta remain separate for each dye. Filters run
before grouping; the representative is selected from the remaining members.

## Colour and material variance

Spaces: `oklab`, `srgb`, `linear`, `hsv`, `hsl`, `hsl-bicone`, `xyz`, `lab`.
RGB coordinates use 0–1; hue uses **turns**. XYZ and CIELAB retain D65. HSL bicone
uses saturation for native value coordinates and chroma for its variance channel.

`value_mode=variance` is independent of colour-space choice. It compares per-channel
population variances computed from every sampled texel, weighted by face area and
alpha. The five displayed mixture clusters do not replace the original samples.
`MaterialStatistics.variance` also computes these values for caller-supplied RGB
texels and weights. Zero-weight samples contribute nothing; invalid weights and
non-finite channels are rejected.

Hue variance minimizes weighted squared shortest arcs around a circular mean;
the sorted unwrap-cut sweep is O(n log n). Units are turns squared. Achromatic
texels are excluded from H, but still contribute to other channels. This avoids
the artificial seam at 0/1. Fixed channel scales preserve comparisons across filters.

Nearest matching uses Euclidean distance in projected coordinates. HSV/HSL value
matching embeds hue on a cylinder/bicone; variance uses three linear axes. This
metric is not CIEDE2000 and applies no construction-preference bias. Legacy CSV
`color` mode retains its existing Oklab/construction preference behaviour.

## Agent and MCP access

The existing `mineagent_block_palette_query` tool adds three modes. It remains a
read-only query and is subject to the existing 16-query batch limit. It never
places blocks or bypasses sandbox/edit/capture boundaries. `palette://metadata`
advertises the new modes and spaces.

| Mode | `query` | Result |
| --- | --- | --- |
| `materials` | Empty or names/IDs/keywords in either language | Filtered, grouped material records |
| `nearest` | `#rrggbb` or `c1,c2,c3` in native channel units; three variances in variance mode | Ranked records with coordinates and distances |
| `dense` | Empty or a material text filter | Paged inverse nearest-fill cells |

Shared options: `color_space` (default `oklab`), `value_mode` (`value`/`variance`),
`geometry_class` (`all`/`cube`/`planes`/`special`/`other`), `group_materials` (true),
`opaque_only` (false), `include_tinted` (true), `block_ids` (optional allowlist),
`sample` (`average` or six face names). Missing face colours fall back to average.
Whole-model variance requires `sample=average`. Opacity filtering uses alpha
coverage >=0.999; geometry and material membership do not imply structural support.

Names, modern IDs, tags and asset families support case-insensitive, Unicode-normalized
multifield token matching and bounded edit-distance fuzzy matching. This is a Java
implementation, not the Fuse.js runtime. Numeric legacy aliases match exactly:
`5:1` resolves spruce planks; bare `5` includes all historical metadata variants.
Unknown numbers do not fuzzy-match another ID. States collapse to current block
types, and modern types have no invented legacy IDs. Searches are capped at 128
characters. `search` applies the material filter separately from a `nearest` target.

`limit` is 1–16 (default 8) for material records. `offset` starts at 0. Dense returns
`page_size` 1–256 cells (default 128). Follow `next_offset` until -1. `block_ids=[]`
means unrestricted. Existing modes `block_id`, `color`, `column`, `text` retain the
CSV contract and optional `extra_columns`.

```json
{"mode":"materials","query":"5:1","geometry_class":"cube"}
{"mode":"nearest","query":"#668833","color_space":"lab","geometry_class":"cube","limit":"8"}
{"mode":"nearest","query":"0.04,0.01,0.02","color_space":"srgb","value_mode":"variance","search":"wool"}
{"mode":"dense","query":"","color_space":"hsv","geometry_class":"cube","page_size":128,"offset":0}
```

## Dense coverage and bounds

The fixed pitch is 0.052 in projected colour space, giving a 51³ base grid over
[-1.3, 1.3] on each axis. First, stable ID ordering reserves one collision-free
integer cell per filtered representative (disable grouping for every visible type).
Then a balanced k-d tree assigns each remaining valid cell its nearest material.
Colours with identical values still have separate reserved seeds. Seed displacement
can put cells outside the theoretical gamut; retaining them preserves membership.
Other cells outside the sRGB inverse projection remain empty. Variance fills its
Cartesian statistical box. Tie breaking is deterministic by block ID.

Each response cell contains integer `x,y,z`, `id`, and `reserved`. These are
**colour-space grid coordinates**, never world placement instructions. Native model
bounds are available through `materials`; the result is not an oversized-block
placement plan. Traversal is bounded to 132,651 base points plus at most 1,163 seeds.
Two immutable grids are cached for pagination, preventing unbounded cache growth.

## Data limits and validation

This is the bundled vanilla representative-state snapshot, not a resource-pack
scanner or multi-view renderer. Statistics use first-frame source texels with baked
reference biome tints, including faces that may be internally occluded. Special
renderer geometry is a static approximation; animations do not alter statistics.
Existing mesh fitting and Python colour helpers retain their current Oklab contract.

`PaletteRegressionTests` checks all eight transforms against numerical fixtures,
inverse projection, weighted/circular variance, geometry and family examples,
Chinese/English/legacy searches, filters, bounded pagination, reserved coverage and
k-d tree results against exhaustive nearest search. It runs in `regressionTest`
and `check` on the unchanged Java 21/Fabric stack. No live world changes are required.

Validation completed 2026-10-05: `check build --offline` passed on Java 21.0.11
with **1,472 regression checks**. Runtime and source JARs contain the analysis
catalog, Java services and GPL notice. No live world placement was performed.
