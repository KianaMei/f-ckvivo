package io.github.offlineglass.hook.adapters.originos_sysui

import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.OriginOsSystemTargets
import io.github.offlineglass.targets.TargetSpec

internal val targetSpec = TargetSpec(
    key = OriginOsSystemTargets.KEY_SYSTEMUI,
    packageName = OriginOsSystemTargets.PKG_SYSTEMUI,
    displayName = "系统界面（OriginOS）",
    source = AdapterSource.DEDICATED,
    ownsFloatingWindowHooks = true,
    hooksAllProcesses = true,
)
