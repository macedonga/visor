package com.macedonga.visor.stage

import com.macedonga.visor.core.link.HomePose
import kotlin.concurrent.Volatile

/**
 * Where the Home's pair stands, frame by frame, for a computer that shows the same pair: the renderer tells, the
 * door for computers listens while one of them follows.
 */
object StagePose {
    @Volatile
    var listener: ((HomePose) -> Unit)? = null
}
