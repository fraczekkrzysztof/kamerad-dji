# Third-party notices

Kamerad is released under the MIT License (see `LICENSE`). This DJI-only fork keeps the original
copyright notice of Horst Tellioglu, the author of upstream
[Kamerad](https://github.com/ho-tell/kamerad). It builds on:

- **karoo-ext-template** (https://github.com/hammerheadnav/karoo-ext-template, Apache-2.0):
  the project scaffolding (Gradle setup, manifest and extension skeleton) was started from this
  template. License text: `licenses/Apache-2.0-karoo-ext-template.txt`.
- **karoo-ext** (https://github.com/hammerheadnav/karoo-ext, Apache-2.0): the Karoo extension
  library, included unmodified in `libs/maven`. License text:
  `libs/maven/io/hammerhead/karoo-ext/LICENSE`.
- **DJI Osmo GPS Controller Demo** (https://github.com/dji-sdk/Osmo-GPS-Controller-Demo):
  DJI's example code and protocol documentation guided Kamerad's own DJI implementation. The demo
  code is offered under the MIT License, copyright (c) 2025 SZ DJI Technology Co., Ltd. The DJI R
  SDK protocol documents in that repository are offered under DJI's End User License Agreement
  (http://developer.dji.com/policies/eula/). Kamerad contains its own implementation and does not
  include demo source files. See `docs/PROTOCOL.md` for the exact sources used.
- Android, Jetpack Compose, Jetpack Glance, Kotlin and kotlinx.coroutines, all Apache-2.0, are
  downloaded by Gradle at build time and are not part of this repository.

DJI and Osmo are trademarks of SZ DJI Technology Co., Ltd. This fork is not affiliated with or
endorsed by DJI or Hammerhead. Kamerad is not affiliated with or endorsed by Hammerhead.
