package io.github.offlineglass.hook.adapters.originos_island

import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.OriginOsSystemTargets
import io.github.offlineglass.targets.TargetSpec

internal val targetSpec = TargetSpec(
    key = OriginOsSystemTargets.KEY_ISLAND,
    packageName = OriginOsSystemTargets.PKG_ISLAND,
    displayName = "原子岛（OriginOS）",
    source = AdapterSource.DEDICATED,
    ownsFloatingWindowHooks = true,
    hooksAllProcesses = true,
)
