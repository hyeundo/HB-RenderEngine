# Changelog

## Unreleased

- Store decoded GLB vertex attributes, indices, and animation samples in primitive arrays. Read the BIN chunk through a shared buffer view.
- Reuse bone matrices across primitives with the same skin and pose, and skip repeated uploads of the same bone matrix list within a GPU pass.
- Track keyframe intervals per animation instance, reuse pose snapshots, and resolve world-space node transforms on demand for sockets.
- Cache Iris material batches, vertex array layouts, and sampler locations. Sample world lighting only when the Iris path needs it.
- Support an opt-in external resource directory for development previews through `runClient -PpreviewResources=<directory>`.
- Add regression coverage for GLB accessor decoding, bone matrix reuse, animation playback and interpolation, and socket transforms.

In a local 1280 × 720 stress test on an RTX 4060 with Iris and Complementary Unbound High, average FPS rose from 97 to 142 at 32 animated models and from 47 to 80 at 64 models, compared with `a282188`. Each stage was sampled for about seven seconds in a flat world. The runs used slightly different player start positions and measured client rendering.

## 0.1.0 — initial public preview (unreleased)

- GLB visual runtime, skeletal animation and GPU skinning with CPU fallback.
- Visual API, animation events, socket queries and server-driven visuals.
- Optional Paper world-background integration.
- Removed private test assets and model-specific defaults for public distribution.
- Added build documentation and CI configuration.

Runtime compatibility and performance remain to be validated for this release.
