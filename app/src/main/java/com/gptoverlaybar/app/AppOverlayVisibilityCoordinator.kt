package com.gptoverlaybar.app

import com.gptoverlaybar.debug.DebugLog
import com.gptoverlaybar.overlay.OverlayDependencies
import com.gptoverlaybar.overlay.OverlayVisibility
import java.util.Collections
import java.util.IdentityHashMap

object AppOverlayVisibilityCoordinator {
    private val lock = Any()
    private val suppressedOwners = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    private val captureOwner = Any()

    val captureVisibility: OverlayVisibility = object : OverlayVisibility {
        override fun hide() = suppress(captureOwner, "capture")
        override fun show() = release(captureOwner, "capture")
    }

    fun suppress(owner: Any, tag: String) {
        synchronized(lock) {
            suppressedOwners.add(owner)
            OverlayDependencies.visibility?.hide()
            DebugLog.d("OverlayVisibility", "suppressed tag=$tag owners=${suppressedOwners.size}")
        }
    }

    fun release(owner: Any, tag: String) {
        synchronized(lock) {
            suppressedOwners.remove(owner)
            if (suppressedOwners.isEmpty()) {
                OverlayDependencies.visibility?.show()
            } else {
                OverlayDependencies.visibility?.hide()
            }
            DebugLog.d("OverlayVisibility", "released tag=$tag owners=${suppressedOwners.size}")
        }
    }
}
