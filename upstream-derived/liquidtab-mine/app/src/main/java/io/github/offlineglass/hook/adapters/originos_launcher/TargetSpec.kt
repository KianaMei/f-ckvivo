package io.github.offlineglass.hook.adapters.originos_launcher

import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.OriginOsSystemTargets
import io.github.offlineglass.targets.TargetSpec

internal val targetSpec = TargetSpec(
    key = OriginOsSystemTargets.KEY_LAUNCHER,
    packageName = OriginOsSystemTargets.PKG_LAUNCHER,
    displayName = "OriginOS 桌面",
    source = AdapterSource.DEDICATED,
    ownsFloatingWindowHooks = true,
)
