package com.stickylanguage.app

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import com.stickylanguage.app.dictionary.KoreanAnalyzer
import com.stickylanguage.app.llm.local.LocalLlmBackend
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class StickyApp : Application() {

    @Inject lateinit var localLlm: LocalLlmBackend
    @Inject lateinit var koreanAnalyzer: KoreanAnalyzer

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var unloadJob: Job? = null

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // TRIM_MEMORY_UI_HIDDEN is lower: it arrives every time the app is hidden, e.g. by the photo picker.
        if (level < ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) return
        if (!::localLlm.isInitialized || !::koreanAnalyzer.isInitialized || unloadJob?.isActive == true) return
        unloadJob = scope.launch {
            koreanAnalyzer.unload()
            localLlm.unloadWhenIdle(stillNeeded = ::isInBackground)
        }
    }

    private fun isInBackground(): Boolean {
        val process = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(process)
        return process.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }
}
