# me-mote logo

A laptop pointer whose tail has come loose as a single dot: the mote.

| File | Use it for |
| --- | --- |
| `logo-light.svg`, `logo-dark.svg` | Main logo, on light and dark backgrounds |
| `logo-stacked-light.svg`, `logo-stacked-dark.svg` | Narrow or square spaces |
| `symbol-light.svg`, `symbol-dark.svg` | Symbol alone, where the name is already shown |
| `symbol-small.svg` | Below 32 px. The gap around the dot is wider |
| `*-black.svg`, `*-white.svg` | One-color printing, engraving, or photos |
| `app-icon.svg`, `app-icon.png` | App icon |

## Colors

| Name | HEX | Use |
| --- | --- | --- |
| Ink | `#141312` | Pointer on light backgrounds, and the icon background |
| Paper | `#F4F2EF` | Pointer on dark backgrounds |
| Amber | `#F8BB71` | Dot on dark backgrounds |
| Deep amber | `#D97F12` | Dot on light backgrounds, where Amber is too pale |

In the app, the pointer uses the text color and the dot uses the wallpaper's accent color.

## Rules

- Keep clear space of at least half the dot's width on every side.
- Minimum height: 24 px for the full logo, 16 px for the symbol.
- Do not rotate it, stretch it, close the gap, or move the dot.
- Only the dot takes an accent color.

The name is set in Space Grotesk Bold and converted to paths, so no font is needed. The app draws the same shape in `Mark.kt`, `ic_mark.xml`, and `ic_stat.xml`; change them together.
