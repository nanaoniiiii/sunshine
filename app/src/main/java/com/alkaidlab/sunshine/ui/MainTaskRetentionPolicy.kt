package com.alkaidlab.sunshine.ui

internal object MainTaskRetentionPolicy {
    fun shouldHide(keepAlive: Boolean, running: Boolean): Boolean = keepAlive && running

    fun isMainTask(activityTaskId: Int, candidateTaskId: Int, baseClass: String?, mainClass: String): Boolean =
        activityTaskId == candidateTaskId && baseClass == mainClass
}
